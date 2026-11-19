#!/usr/bin/env python3
"""Compare repeated native load measurements from android_smoke.py or regression-matrix.py."""
import argparse
import json
import math
from pathlib import Path
import re
from statistics import median
import sys

DEVICE = ('model', 'sdk', 'abi', 'build_fingerprint', 'hardware_sha256')
DISPLAY = ('width_px', 'height_px', 'density_dpi', 'width_dp', 'height_dp')
WORK = ('start_mode', 'workload_sha256', 'cycles', 'tab_taps', 'mix_swipes')


def require(condition, message):
    if not condition:
        raise ValueError(message)


def positive(value):
    return type(value) in (float, int) and math.isfinite(value) and value > 0


def extract(path, profile):
    if path.is_dir():
        path = path / 'matrix.json'
    report = json.loads(path.read_text(encoding='utf-8'))
    if 'outputs' in report:
        output = report['outputs'].get(profile, {})
        require('error' not in output and 'stress' in output, f'missing or failed {profile} stress')
        return output['stress']
    require(report.get('status') == 'passed', 'missing or incomplete matrix')
    rows = [row for row in report['tests'] if row.get('name') == profile + '-load']
    require(len(rows) == 1 and rows[0].get('pass') is True, f'missing or failed {profile}-load')
    return rows[0]


def sample(path, profile, min_frames):
    row = extract(path, profile)
    ctx = row.get('context', {})
    require(ctx.get('schema') == 1, 'run metadata unavailable, repeat using the current QA runner')
    for field in (*DEVICE, 'start_mode', 'run_id', 'apk_sha256', 'workload_sha256'):
        require(isinstance(ctx.get(field), str) and ctx[field].strip(), f'missing {field}')
    for field in ('hardware_sha256', 'apk_sha256', 'workload_sha256'):
        require(re.fullmatch('[0-9a-f]{64}', ctx[field]), f'invalid {field}')
    require(ctx['start_mode'] in ('force-stop', 'warm'), 'invalid start mode')
    require(all(positive(ctx.get(k)) for k in DISPLAY), 'missing viewport geometry')
    for axis in ('width', 'height'):
        actual = ctx[axis + '_px'] * 160 / ctx['density_dpi']
        require(abs(actual - ctx[axis + '_dp']) < .051, f'inconsistent {axis} in px and dp')
    cycles = row.get('cycles')
    require(type(cycles) is int and cycles > 0 and row.get('tab_taps') == 5 * cycles
            and row.get('mix_swipes') == cycles, 'incomplete navigation workload')
    pss = row.get('pss_kib', [])
    require(len(pss) == 2 + cycles // 2 and all(positive(x) for x in pss)
            and row.get('pss_peak_kib') == max(pss), 'missing or inconsistent raw PSS samples')
    frames = row.get('frames', {})
    require(type(frames.get('sample_n')) is int and frames['sample_n'] >= min_frames,
            f'fewer than {min_frames} measured frames')
    require(positive(frames.get('median_ms')) and positive(frames.get('p95_ms'))
            and frames['p95_ms'] >= frames['median_ms'], 'invalid frame timing distribution')
    key = {k: ctx[k] for k in (*DEVICE, *DISPLAY, 'start_mode', 'workload_sha256')}
    key.update({k: row[k] for k in ('cycles', 'tab_taps', 'mix_swipes')})
    return key, ctx['apk_sha256'], ctx['run_id'], (max(pss) / 1024, frames['median_ms'], frames['p95_ms'])


def group(paths, profile, min_frames, min_runs, used):
    require(len(paths) >= min_runs, f'need at least {min_runs} independent reports per APK')
    measurements = []
    match = None
    apk = None
    for path in paths:
        try:
            key, build, run_id, metrics = sample(path, profile, min_frames)
            require(run_id not in used, 'duplicate run, including copies reused across groups')
            used.add(run_id)
            if match is not None:
                require(key == match, 'measurement conditions differ: ' + differences(match, key))
                require(build == apk, 'group contains different installed APKs')
            match, apk = key, build
            measurements.append(metrics)
        except (KeyError, ValueError, OSError, TypeError, AttributeError) as exc:
            raise ValueError(f'{path}: {exc}') from exc
    return match, apk, measurements


def differences(a, b):
    return ', '.join(k for k in (*DEVICE, *DISPLAY, *WORK) if a[k] != b[k])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--baseline', required=True, nargs='+', type=Path)
    parser.add_argument('--candidate', required=True, nargs='+', type=Path)
    parser.add_argument('--profile', default='reference')
    parser.add_argument('--min-runs', type=int, default=5, help='independent runs per group, minimum 5')
    parser.add_argument('--min-frames', type=int, default=60, help='valid timed frames per run, minimum 20')
    parser.add_argument('--percent', type=float, default=15, help='relative tolerance for each metric')
    parser.add_argument('--pss-mib', type=float, default=8, help='absolute tolerance for sampled peak PSS')
    parser.add_argument('--median-ms', type=float, default=2, help='absolute tolerance for median frame time')
    parser.add_argument('--p95-ms', type=float, default=4, help='absolute tolerance for p95 frame time')
    args = parser.parse_args()
    if args.min_runs < 5 or args.min_frames < 20:
        parser.error('require at least five independent reports and twenty measured frames per report')
    if any(not math.isfinite(v) or v < 0 for v in (args.percent, args.pss_mib, args.median_ms, args.p95_ms)):
        parser.error('tolerances must be finite and nonnegative')
    used = set()
    try:
        key, before_apk, before = group(args.baseline, args.profile, args.min_frames, args.min_runs, used)
        other, after_apk, after = group(args.candidate, args.profile, args.min_frames, args.min_runs, used)
        require(key == other, 'incompatible groups: ' + differences(key, other))
    except ValueError as error:
        parser.exit(2, f'Insufficient or incompatible data: {error}\n')

    results = []
    for i, (metric, absolute) in enumerate((('sampled_peak_pss_mib', args.pss_mib),
                                            ('frame_median_ms', args.median_ms), ('frame_p95_ms', args.p95_ms))):
        baseline = [x[i] for x in before]
        candidate = [x[i] for x in after]
        b, c = median(baseline), median(candidate)
        budget = max(absolute, b * args.percent / 100)
        results.append({'metric': metric, 'baseline': baseline, 'candidate': candidate,
                        'baseline_median': b, 'candidate_median': c, 'delta': c - b,
                        'allowed_increase': budget, 'pass': c <= b + budget})
    passed = all(row['pass'] for row in results)
    print(json.dumps({'conditions': key, 'baseline_apk': before_apk, 'candidate_apk': after_apk,
                      'results': results, 'pass': passed}, indent=2))
    return 0 if passed else 1


if __name__ == '__main__':
    sys.exit(main())
