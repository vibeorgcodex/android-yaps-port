#!/usr/bin/env python3
"""Run isolated demo, storage, playback, responsive detail and load checks against installed APKs."""
import argparse
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
import time
from pathlib import Path

from android_smoke import Device, PACKAGE, PROFILES, measure

PUBLIC_BOOK_SCOPE = 'public-book-showcase'
PERSONAL_SCOPES = ('personal-storefront', 'personal-catalog', 'personal-wave', PUBLIC_BOOK_SCOPE, 'public-book-navigation', 'artwork-codecs')
UI15 = ('discovery-shelves', 'search-target', 'search-entities', 'search-providers', 'smart-downloads', 'collection-pages', 'music-controls', 'music-pages', 'services', 'sports', 'feedback-save', 'feedback-like', 'mix-art', 'book-editions', 'book-reading', 'overflow')
SCOPES = UI15 + ('demo', 'details', 'components', 'design', 'material', 'music-feed', 'library', 'playback', 'import-ui', 'public-votes', 'load')


def digest(path):
    with path.open('rb') as handle:
        return hashlib.file_digest(handle, 'sha256').hexdigest()


def installed_artifact(device, package, expected):
    location = device.shell('pm', 'path', package)
    base = next((line.removeprefix('package:') for line in location.splitlines()
                 if line.startswith('package:') and line.endswith('/base.apk')), None)
    if not base:
        raise RuntimeError(f'{package} has no installed base APK')
    with tempfile.TemporaryDirectory(prefix='yaps-installed-') as tmp:
        copy = Path(tmp) / 'base.apk'
        device.run('pull', base, copy, timeout=90)
        actual = digest(copy)
    if expected and actual != digest(expected):
        raise RuntimeError(f'{package} installed SHA-256 {actual} differs from {expected}')
    return {'package': package, 'installed_sha256': actual, 'compared_with': str(expected) if expected else None}


def run_scope(device, scope, output, dimensions):
    runner = device.package + '.test/org.vibeorg.yaps.LibraryChecks'
    args = ['shell', 'am', 'instrument', '-w', '-r', '-e', 'scope', scope, runner]
    with output.open('w', encoding='utf-8') as transcript_file:
        run = subprocess.run(device.prefix + args, stdout=transcript_file, stderr=subprocess.STDOUT, timeout=210)
    transcript = output.read_text(encoding='utf-8')
    marker = {'library': 'LibraryChecks', 'playback': 'PlaybackChecks'}.get(scope, scope)
    if run.returncode or not re.search(r'(?m)^PASS ' + re.escape(marker) + r'\b', transcript) \
            or not re.search(r'(?m)^INSTRUMENTATION_CODE: -1\s*$', transcript):
        frame = re.search(r'(?m)^QA_FAILURE_FRAME=(/[^\r\n]+/qa-failed-[a-z-]+-\d+\.png)$', transcript)
        if frame:
            device.run('pull', frame[1], output.with_suffix('.png'), timeout=30)
        raise RuntimeError(f'{scope} failed, see {output.name}')
    row = {'transcript': output.name}
    for key, remote in re.findall(r'(?m)^QA_SCREEN_([a-z0-9-]+)=(/[^\r\n]+/qa-[a-z0-9-]+\.png)$', transcript):
        frame = output.with_name(f'{output.stem}-{key}.png')
        device.run('pull', remote, frame, timeout=30)
        row.setdefault('screenshots', []).append(frame.name)
    if scope == 'music-controls':
        saved = re.search(r'(?m)^QA_MINI_DRAG=(/[^\r\n]+/qa-mini-drag\.png)$', transcript)
        if saved:
            frame = output.with_name(output.stem + '-swipe.png')
            device.run('pull', saved[1], frame, timeout=30)
            row['swipe_frame'] = frame.name
    if scope == 'material':
        for phase, remote in re.findall(r'(?m)^QA_MATERIAL_(BEFORE|AFTER)=(/[^\r\n]+/qa-material-[a-z]+\.png)$', transcript):
            frame = output.with_name(f'{output.stem}-{phase.lower()}.png')
            device.run('pull', remote, frame, timeout=30)
            row[f'{phase.lower()}_frame'] = frame.name
    viewport = re.search(r'viewport_dp=(\d+)x(\d+)', transcript)
    if scope in UI15 + PERSONAL_SCOPES + ('details', 'components', 'profile', 'design', 'material', 'music-feed',
                 'demo-enable', 'demo-return', 'import-ui', 'public-votes'):
        if not viewport:
            raise RuntimeError(f'{scope} measurement is missing')
        w, h = map(int, viewport.groups())
        # A system navigation bar can reserve space on either edge when rotating.
        delta = (dimensions[0] - w, dimensions[1] - h)
        if not all(-2 <= difference <= 100 for difference in delta) or min(delta) > 2:
            raise RuntimeError(f'app measured {w}x{h} dp, display requested {dimensions}')
        row.update(viewport_dp=[w, h], checks=int(re.search(r'(\d+) checks;', transcript)[1]))
        observed = re.search(r'workload_cpu_ms=(\d+) elapsed_ms=(\d+) initial_pss_kib=(\d+) final_pss_kib=(\d+)', transcript)
        if observed:
            cpu, elapsed, initial, final = map(int, observed.groups())
            row['instrumented_process'] = {'cpu_ms': cpu, 'elapsed_ms': elapsed,
                    'cpu_percent_of_one_core': round(cpu * 100 / elapsed, 1) if elapsed else None,
                    'pss_start_kib': initial, 'pss_end_kib': final}
    return row


def media_frames(args):
    target = args.output / 'media-frames'
    command = [sys.executable, str(Path(__file__).with_name('capture-media-frames.py')),
               '--adb', args.adb, '--output', str(target)]
    if args.serial:
        command += ['--serial', args.serial]
    subprocess.run(command, check=True, timeout=360)
    return {'transcript': 'media-frames/media-frames.txt',
            'screenshots': sorted(str(path.relative_to(args.output)) for path in target.glob('*.png'))}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--adb', default=os.environ.get('ADB', 'adb'))
    parser.add_argument('--serial', default=os.environ.get('ANDROID_SERIAL'))
    parser.add_argument('--application-id', default=PACKAGE, help='installed app or UID-specific personal package')
    parser.add_argument('--apk', type=Path, required=True, help='expected installed application APK')
    parser.add_argument('--test-apk', type=Path, required=True, help='expected installed instrumentation APK')
    parser.add_argument('--output', type=Path, required=True, help='new evidence directory')
    parser.add_argument('--profiles', nargs='+', choices=('current', *PROFILES), default=list(PROFILES))
    parser.add_argument('--suites', nargs='+', choices=(*SCOPES, *PERSONAL_SCOPES, 'profile', 'media-frames'), default=list(SCOPES))
    parser.add_argument('--rounds', type=int, default=3)
    parser.add_argument('--repeat-demo', action='store_true',
                        help='repeat the complete menu, profile and cold-restart route at each screen size')
    parser.add_argument('--settings-backdrop', action='store_true',
                        help='put Android Settings beneath the test before resizing to landscape')
    parser.add_argument('--load-profile', choices=('current', *PROFILES),
                        help='limit the timed load suite to one of the requested profiles')
    args = parser.parse_args()
    if args.application_id in (PACKAGE+'.demo.plus', PACKAGE+'.demo.likes'):
        if any(suite not in (PUBLIC_BOOK_SCOPE, 'artwork-codecs') for suite in args.suites):
            parser.error('For a selected demo APK use the public-book-showcase suite')
    elif args.application_id != PACKAGE:
        if not re.fullmatch(re.escape(PACKAGE) + r'\.personal\.u[0-9a-f]{16}', args.application_id):
            parser.error('Expected the standard, demo or owner application ID')
        if any(suite not in PERSONAL_SCOPES for suite in args.suites):
            parser.error('Select a personal catalog, music wave or public book showcase suite')
    if 'media-frames' in args.suites and 'reference' not in args.profiles:
        parser.error('media-frames requires the reference profile')
    if args.load_profile and args.load_profile not in args.profiles:
        parser.error('--load-profile must be in --profiles')
    if args.rounds < 1:
        parser.error('--rounds must be positive')
    args.output.mkdir(parents=True, exist_ok=False)
    device = Device(args.adb, args.serial, args.application_id)
    report = {'suites': args.suites, 'profiles': args.profiles, 'settings_backdrop': args.settings_backdrop,
              'repeat_demo': args.repeat_demo,
              'tests': [], 'status': 'running'}
    failed = False

    def save():
        draft = args.output / 'matrix.tmp'
        draft.write_text(json.dumps(report, indent=2, ensure_ascii=False) + '\n', encoding='utf-8')
        draft.replace(args.output / 'matrix.json')

    def step(name, action):
        nonlocal failed
        start = time.monotonic()
        row = {'name': name}
        report['tests'].append(row)
        save()
        print(name, flush=True)
        try:
            row.update(action())
            row['pass'] = True
        except (RuntimeError, ValueError, OSError, AssertionError, subprocess.SubprocessError) as error:
            row.update({'pass': False, 'error': str(error)})
            failed = True
            print(f'FAIL {name}: {error}', file=sys.stderr, flush=True)
            try:
                windows = device.run('shell', 'dumpsys', 'window', 'windows', timeout=15)
                focus = re.search(r'(?m)^\s*mCurrentFocus=(.*)$', windows)
                if focus:
                    row['focused_window_after_failure'] = focus[1].strip()
            except (OSError, subprocess.SubprocessError):
                pass
            try:
                device.shell('am', 'force-stop', device.package)
            except (OSError, subprocess.SubprocessError):
                pass
        finally:
            row['elapsed_s'] = round(time.monotonic() - start, 2)
            save()
        return row['pass']

    save()
    try:
        report['device'] = {name: device.shell('getprop', key) for name, key in (
            ('model', 'ro.product.model'), ('sdk', 'ro.build.version.sdk'), ('abi', 'ro.product.cpu.abi'))}
        report['artifacts'] = [installed_artifact(device, device.package, args.apk),
                               installed_artifact(device, device.package + '.test', args.test_apk)]
        save()
        with device.displays() as select:
            for profile_index, profile in enumerate(args.profiles):
                if args.settings_backdrop and profile == 'landscape':
                    response = device.run('shell', 'am', 'start', '-W', '-a', 'android.settings.SETTINGS', timeout=70)
                    if 'Status: ok' not in response:
                        raise RuntimeError('Android Settings could not start before rotating: ' + response)
                w, h, density = select(profile)
                dim = (round(w * 160 / density), round(h * 160 / density))
                for suite in args.suites:
                    if profile_index and (suite in ('library', 'playback', 'import-ui', 'design', 'material', 'music-feed') or suite == 'demo' and not args.repeat_demo):
                        continue
                    name = profile + '-' + suite
                    if suite == 'media-frames':
                        if profile == 'reference':
                            step(name, lambda: media_frames(args))
                        continue
                    if suite == 'load':
                        if args.load_profile and profile != args.load_profile:
                            continue
                        step(name, lambda: measure(device, args.rounds))
                        continue
                    phases = ('demo-enable', 'demo-return') if suite == 'demo' else (suite,)
                    for phase in phases:
                        if phase == 'demo-return':
                            device.shell('am', 'force-stop', device.package)
                        name = profile + '-' + phase
                        if not step(name, lambda: run_scope(device, phase, args.output / (name + '.txt'), dim)):
                            break
    except (ValueError, OSError, RuntimeError, AssertionError, subprocess.SubprocessError) as error:
        failed = True
        report['error'] = str(error)
    except BaseException as error:
        # Preserve process cancellation and unexpected errors without publishing a partial pass.
        failed = True
        report['error'] = type(error).__name__ + (f': {error}' if str(error) else '')
        raise
    finally:
        report['status'] = 'failed' if failed else 'passed'
        save()
    return int(failed)


if __name__ == '__main__':
    sys.exit(main())
