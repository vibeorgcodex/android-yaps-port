#!/usr/bin/env python3
"""Run interactions against an installed APK and record timings from Android."""
import argparse
import contextlib
import csv
import hashlib
import inspect
import json
import os
from pathlib import Path
import platform
import re
import statistics
import subprocess
import sys
import time
import tempfile
import uuid
import xml.etree.ElementTree as ET

from android_views import PACKAGE, TAB_NAMES, parse_views

ACTIVITY = PACKAGE + '/.MainActivity'
TABS = ('Главная', 'Музыка', 'Кинопоиск', 'Книги', 'Моё')
TAB_IDS = dict(zip(TABS, (PACKAGE + ':id/tab_' + kind
                          for kind in ('home', 'music', 'cinema', 'books', 'collection'))))
PROFILES = {
    'compact': (320, 640, 160),
    'reference': (402, 874, 160),
    'landscape': (1024, 640, 160),
    'tablet': (800, 1100, 160),
}
BOUNDS = re.compile(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]')
DUMP_PATH = '/data/local/tmp/yaps-qa-window.xml'


def percentile(values, proportion):
    ordered = sorted(values)
    return ordered[int((len(ordered) - 1) * proportion + 0.5)] if ordered else None


def matching(node, label, field):
    candidates = [node.get(field, '')] if field else [node.get('text', ''), node.get('content-desc', '')]
    return any(label.fullmatch(candidate) if hasattr(label, 'fullmatch') else label == candidate
               for candidate in candidates)


def bounds(node):
    match = BOUNDS.fullmatch(node.get('bounds', ''))
    if match is None:
        raise AssertionError('Missing bounds for ' + str(node.attrib))
    return tuple(map(int, match.groups()))


class Device:
    def __init__(self, adb, serial):
        self.prefix = [adb]
        if serial:
            self.prefix += ['-s', serial]

    def run(self, *args, timeout=45):
        process = subprocess.run(self.prefix + list(map(str, args)), check=True, timeout=timeout,
                                 stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        return process.stdout.strip()

    def shell(self, *args):
        return self.run('shell', *args)

    def dump(self):
        xml = self.shell(f'rm -f {DUMP_PATH} && uiautomator dump --compressed {DUMP_PATH} >/dev/null'
                         f' && cat {DUMP_PATH}')
        tree = ET.fromstring(xml)
        return [node for node in tree.iter('node') if node.get('package') == PACKAGE]

    def wait(self, label, field=None, clickable=False, timeout=15):
        deadline = time.monotonic() + timeout
        seen = []
        while time.monotonic() < deadline:
            try:
                seen = self.dump()
            except (subprocess.SubprocessError, ET.ParseError, AssertionError):
                continue
            for node in seen:
                if matching(node, label, field) and (not clickable or node.get('clickable') == 'true'):
                    return node
        labels = sorted({node.get('text', '') or node.get('content-desc', '') for node in seen})
        raise AssertionError(f'Cannot find {label!s}; visible labels: {labels}')

    def tap(self, label, field=None, clickable=True):
        self.tap_node(self.wait(label, field, clickable))

    def tap_node(self, node):
        x1, y1, x2, y2 = bounds(node)
        self.shell('input', 'tap', (x1 + x2) // 2, (y1 + y2) // 2)

    def start(self, stop=True):
        if stop:
            self.shell('am', 'force-stop', PACKAGE)
        output = self.shell('am', 'start', '-W', '-n', ACTIVITY)
        match = re.search(r'^TotalTime:\s*(\d+)', output, re.M)
        if 'Status: ok' not in output or not match:
            raise AssertionError(output)
        return int(match.group(1))

    def tab(self, label):
        self.tap(TAB_IDS[label], 'resource-id')

    def search(self, query):
        finder = self.wait('Поиск')
        left, top, right, bottom = bounds(finder)
        self.tap_node(finder)
        if right - left <= bottom - top + 2:
            self.tap('Поиск')
        self.tap('Поисковый запрос', 'content-desc', clickable=False)
        self.shell('input', 'text', query.replace(' ', '%s'))
        if 'mInputShown=true' in self.shell('dumpsys', 'input_method'):
            self.shell('input', 'keyevent', 'KEYCODE_BACK')

    def pss(self):
        result = self.shell('dumpsys', 'meminfo', PACKAGE)
        match = re.search(r'TOTAL PSS:\s*(\d+)', result)
        if not match:
            match = re.search(r'^\s*TOTAL\s+(\d+)', result, re.M)
        if not match:
            raise AssertionError('PSS unavailable')
        return int(match.group(1))

    def cpu_stat(self):
        output = self.shell('dumpsys', 'cpuinfo')
        line = next((line.strip() for line in output.splitlines()
                     if re.search(rf'/\s*{re.escape(PACKAGE)}:', line)), None)
        match = re.search(r'\+?([\d.]+)%', line or '')
        # dumpsys omits processes with zero ticks in the sampling window.
        return float(match.group(1)) if match else None

    def framebuffer(self):
        raw = self.shell('wm', 'size')
        width, height = map(int, re.findall(r'(\d+)x(\d+)', raw)[-1])
        density = int(re.findall(r'(\d+)', self.shell('wm', 'density'))[-1])
        return width, height, density

    @contextlib.contextmanager
    def displays(self):
        old_size = self.shell('wm', 'size')
        old_density = self.shell('wm', 'density')
        original = tuple(map(int, re.findall(r'(\d+)x(\d+)', old_size)[-1])) + (
            int(re.findall(r'\d+', old_density)[-1]),)
        active = list(original)
        changed_size = changed_density = False

        def select(profile):
            nonlocal changed_size, changed_density
            width, height, density = original if profile == 'current' else PROFILES[profile]
            if density != active[2]:
                changed_density = True
                self.shell('wm', 'density', density)
                active[2] = density
            if (width, height) != tuple(active[:2]):
                changed_size = True
                self.shell('wm', 'size', f'{width}x{height}')
                active[:2] = [width, height]
            return width, height, density

        try:
            yield select
        finally:
            try:
                if changed_size:
                    self.shell('wm', 'size', override(old_size))
            finally:
                if changed_density:
                    self.shell('wm', 'density', override(old_density))

    @contextlib.contextmanager
    def display(self, profile):
        if profile == 'current':
            yield
        else:
            with self.displays() as select:
                select(profile)
                yield


def override(output):
    match = re.search(r'Override \w+: (\S+)', output)
    return match.group(1) if match else 'reset'


def frames_report(snapshot):
    total = re.search(r'^Total frames rendered:\s*(\d+)', snapshot, re.M)
    janky = re.search(r'^Janky frames:\s*(\d+)', snapshot, re.M)
    reset = re.search(r'^Stats since:\s*(\d+)ns', snapshot, re.M)
    start_of_sample = int(reset[1]) if reset else 0
    spans = []
    lines = snapshot.splitlines()
    for index, line in enumerate(lines):
        if not line.startswith('Flags,'):
            continue
        for row in csv.DictReader(lines[index:]):
            try:
                flags = int(row['Flags'])
                start = int(row['IntendedVsync'])
                finish = int(row['FrameCompleted'])
            except (KeyError, TypeError, ValueError):
                break
            span = (finish - start) / 1_000_000
            if flags == 0 and start >= max(1, start_of_sample) and finish != (1 << 63) - 1 and span > 0:
                spans.append(span)
    if not total or int(total.group(1)) == 0 or not spans:
        raise AssertionError('No valid rendered frames after UI load')
    return {
        'rendered_total': int(total.group(1)),
        'janky_platform_count': int(janky.group(1)) if janky else None,
        'sample_n': len(spans),
        'median_ms': round(statistics.median(spans), 2),
        'p95_ms': round(percentile(spans, 0.95), 2),
        'max_ms': round(max(spans), 2),
        'frames_over_100_ms': sum(span > 100 for span in spans),
    }


def verify_navigation(device, density):
    nodes = []
    device.wait(TAB_IDS[TABS[0]], 'resource-id', clickable=True)
    visible = device.dump()
    taps = {}
    for label in TABS:
        tab = next((node for node in visible if matching(node, TAB_IDS[label], 'resource-id')
                    and node.get('clickable') == 'true'), None)
        if tab is None:
            raise AssertionError(f'No accessible tab {label}')
        taps[label] = tab
        x1, y1, x2, y2 = bounds(tab)
        dp = 160.0 / density
        nodes.append((label, (x2 - x1) * dp, (y2 - y1) * dp, x1, x2))
    for label, width, height, _, _ in nodes:
        if min(width, height) < 47:
            raise AssertionError(f'{label} target {width:.1f}×{height:.1f} dp (<48dp)')
    if any(left[-1] > right[-2] + 1 for left, right in zip(nodes, nodes[1:])):
        raise AssertionError(f'Bottom tab hit areas overlap: {[(label, a, b) for label, _, _, a, b in nodes]}')
    for label in TABS[1:] + TABS[:1]:
        device.tap_node(taps[label])
        if device.wait(TAB_IDS[label], 'resource-id', clickable=True).get('selected') != 'true':
            raise AssertionError(f'Tab {label} did not become selected')
    return {label: [round(width, 1), round(height, 1)] for label, width, height, *_ in nodes}


def verify_home(device, density):
    recent = device.wait(PACKAGE + ':id/recent_row', 'resource-id')
    card = device.wait(PACKAGE + ':id/promo_center_art', 'resource-id', clickable=True)
    old = card.get('content-desc', '')
    x1, y1, x2, y2 = bounds(card)
    card_width = (x2 - x1) * 160 / density
    if not 190 <= card_width <= 275:
        raise AssertionError(f'Mix card outside source geometry envelope: {card_width:.1f} dp')
    if y2 - y1 < density * 0.25:
        raise AssertionError('No visible swipeable mix card')
    y = (y1 + y2) // 2
    device.shell('input', 'swipe', x1 + (x2 - x1) * 3 // 4, y, x1 + 4, y, 250)
    successor = device.wait(re.compile(rf'^(?!{re.escape(old)}$)Открыть рекомендацию: .+'),
                            'content-desc', clickable=True)
    return {'mix_before': old, 'mix_after': successor.get('content-desc'),
            'mix_card_width_dp': round(card_width, 1),
            'recent_height_dp': round((bounds(recent)[3] - bounds(recent)[1]) * 160 / density, 1)}


def verify_dimensions(device, density, width):
    tab_geometry = re.compile(r'(\d+),(\d+)-(\d+),(\d+)\s+[^\n]*?app:id/(tab_\w+)\b')
    ids = [resource.split('/')[-1] for resource in TAB_IDS.values()]
    deadline = time.monotonic() + 35
    sizes = {}
    while time.monotonic() < deadline:
        hierarchy = device.shell('dumpsys', 'activity', 'top')
        sizes = {match[4]: tuple(map(int, match[:4])) for match in tab_geometry.findall(hierarchy)}
        targets = [sizes[kind] for kind in ids if kind in sizes]
        if len(targets) == len(TABS) and 0.85 * width <= targets[-1][2] <= width + 1:
            break
    else:
        raise AssertionError(f'App did not lay out navigation at {width}px; last View coordinates: {sizes}')
    navigation = {label: [round((x2 - x1) * 160 / density, 1),
                          round((y2 - y1) * 160 / density, 1)]
                  for label, (x1, y1, x2, y2) in zip(TABS, targets)}
    if any(min(size) < 47 for size in navigation.values()):
        raise AssertionError(f'Navigation target too small: {navigation}')
    if any(left[2] > right[0] for left, right in zip(targets, targets[1:])):
        raise AssertionError(f'Navigation View overlap: {targets}')
    return {'navigation_targets_dp': navigation}


def verify_collection(device):
    device.start()
    title = 'Интерстеллар'
    device.search('interstellar')
    device.tap(title, clickable=False)
    save = device.wait('org.vibeorg.yaps:id/save_button', 'resource-id', clickable=True)
    already_saved = save.get('content-desc') == 'Убрать из Моего'
    if not already_saved:
        device.tap_node(save)
        device.wait('Убрать из Моего')
        already_saved = False
    try:
        device.start()
        device.tab('Моё')
        device.wait(title)
    finally:
        if not already_saved:
            device.tap(title, clickable=False)
            device.tap('Убрать из Моего', clickable=False)
            device.wait('Сохранить')
    return {'search': title, 'survived_process_restart': True}


def verify_media(device):
    output = device.shell('am', 'instrument', '-w', '-r', '-e', 'scope', 'playback',
                          PACKAGE + '.test/org.vibeorg.yaps.LibraryChecks')
    summary = next((line for line in output.splitlines() if line.startswith('PASS PlaybackChecks:')), None)
    if not summary or 'INSTRUMENTATION_CODE: -1' not in output:
        raise AssertionError(output)
    return {'instrumentation': summary}


def installed_apk_sha256(device):
    location = next((line[8:] for line in device.shell('pm', 'path', PACKAGE).splitlines()
                     if line.startswith('package:') and line.endswith('/base.apk')), None)
    if not location:
        raise AssertionError('Installed base APK not found')
    try:
        apk_hash = device.shell('sha256sum', location).split()[0]
    except (subprocess.SubprocessError, IndexError):
        apk_hash = ''
    if not re.fullmatch('[0-9a-f]{64}', apk_hash):
        with tempfile.TemporaryDirectory(prefix='yaps-perf-') as scratch:
            copy = Path(scratch) / 'base.apk'
            device.run('pull', location, copy, timeout=90)
            apk_hash = hashlib.sha256(copy.read_bytes()).hexdigest()
    return apk_hash


def load_context(device, warm):
    """Identify comparable measurements before resetting the frame counters."""
    model, sdk, abi, build = (device.shell('getprop', prop) for prop in (
        'ro.product.model', 'ro.build.version.sdk', 'ro.product.cpu.abi', 'ro.build.fingerprint'))
    serial = device.run('get-serialno')
    identity = serial
    if device.shell('getprop', 'ro.kernel.qemu') == '1':
        # The same emulator port can be reused on different hosts and for different AVDs.
        avd = device.shell('getprop', 'ro.boot.qemu.avd_name') or device.shell('getprop', 'ro.hardware')
        identity = '|'.join([serial, avd, platform.node(), platform.machine(), str(os.cpu_count())])
    hardware = hashlib.sha256(identity.encode()).hexdigest()
    workload = ''.join(inspect.getsource(fn) for fn in
                       (measure, frames_report, percentile, Device.pss, parse_views)) + repr(TAB_NAMES)
    width, height, dpi = device.framebuffer()
    return {'schema': 1, 'run_id': str(uuid.uuid4()), 'hardware_sha256': hardware,
            'model': model, 'sdk': sdk, 'abi': abi, 'build_fingerprint': build,
            'width_px': width, 'height_px': height, 'density_dpi': dpi,
            'width_dp': round(width * 160 / dpi, 1), 'height_dp': round(height * 160 / dpi, 1),
            'start_mode': 'warm' if warm else 'force-stop',
            'workload_sha256': hashlib.sha256(workload.encode()).hexdigest(),
            'apk_sha256': installed_apk_sha256(device)}


def measure(device, rounds, warm=False):
    context = load_context(device, warm)
    cold_launch = None
    if not warm:
        device.shell('am', 'force-stop', PACKAGE)
        launch = device.run('shell', 'am', 'start', '-W', '-n', ACTIVITY, '--es', 'qa_session', 'regression', timeout=75)
        status = re.search(r'(?m)^Status: (ok|timeout)\s*$', launch)
        if not status:
            raise AssertionError('Android did not finish starting the load-test activity: ' + launch)
        cold_launch = {'status': status[1], 'am_start': launch}
    deadline = time.monotonic() + 55
    visible = {}
    while time.monotonic() < deadline:
        visible = parse_views(device.shell('dumpsys', 'activity', 'top'))
        if all(tab in visible for tab in TAB_NAMES) and 'promo_center_art' in visible \
                and visible['tab_home']['selected']:
            break
    else:
        raise AssertionError(f"No app toolbar geometry: {sorted(visible)}")

    def tap(name):
        x1, y1, x2, y2 = visible[name]['bounds']
        device.shell('input', 'tap', (x1 + x2) // 2, (y1 + y2) // 2)

    pss_samples = [device.pss()]
    device.shell('dumpsys', 'gfxinfo', PACKAGE, 'reset')
    cpu_samples = []
    for cycle in range(rounds):
        for tab in TAB_NAMES[1:] + TAB_NAMES[:1]:
            tap(tab)
            deadline = time.monotonic() + 25
            while time.monotonic() < deadline:
                visible = parse_views(device.shell('dumpsys', 'activity', 'top'))
                if visible.get(tab, {}).get('selected'):
                    break
                time.sleep(0.15)
            else:
                raise AssertionError(f"Load cycle {cycle + 1} did not reach {tab}")
        current = parse_views(device.shell('dumpsys', 'activity', 'top'))
        if not current.get('tab_home', {}).get('selected') or 'promo_center_art' not in current:
            raise AssertionError("Load replay did not return to the Home card")
        x1, y1, x2, y2 = current['promo_center_art']['bounds']
        y = (y1 + y2) // 2
        device.shell('input', 'swipe', x1 + (x2 - x1) * 3 // 4, y, x1 + 4, y, 250)
        cpu = device.cpu_stat()
        if cpu is not None:
            cpu_samples.append(cpu)
        if cycle % 2 == 1:
            pss_samples.append(device.pss())
    pss_samples.append(device.pss())
    profile = device.shell('dumpsys', 'gfxinfo', PACKAGE, 'framestats')
    return {
        'context': context,
        'cold_launch': cold_launch,
        'cycles': rounds,
        'tab_taps': 5 * rounds,
        'mix_swipes': rounds,
        'pss_kib': pss_samples,
        'pss_end_growth_kib': pss_samples[-1] - pss_samples[0],
        'pss_peak_kib': max(pss_samples),
        'cpuinfo_observed_percent': cpu_samples,
        'frames': frames_report(profile),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--adb', default=os.environ.get('ADB', 'adb'))
    parser.add_argument('--serial', default=os.environ.get('ANDROID_SERIAL'))
    parser.add_argument('--profiles', nargs='+', default=['current'], choices=['current', *PROFILES])
    parser.add_argument('--rounds', type=int, default=4)
    parser.add_argument('--starts', type=int, default=3)
    parser.add_argument('--suite', choices=['dimensions', 'layout', 'functional', 'performance', 'complete'],
                        default='complete')
    parser.add_argument('--warm', action='store_true', help='measure the already displayed Home screen')
    parser.add_argument('--json', type=Path)
    args = parser.parse_args()
    if args.rounds < 1 or args.starts < 1:
        parser.error('rounds and starts must be positive')
    device = Device(args.adb, args.serial)
    report = {
        'device': device.shell('getprop', 'ro.product.model'),
        'sdk': device.shell('getprop', 'ro.build.version.sdk'),
        'abi': device.shell('getprop', 'ro.product.cpu.abi'),
        'outputs': {},
    }
    failed = False
    for profile in args.profiles:
        print(f'Running {profile} ...', file=sys.stderr, flush=True)
        result = {}
        report['outputs'][profile] = result
        try:
            with device.display(profile):
                width, height, density = device.framebuffer()
                result.update({
                    'width_dp': round(width * 160 / density, 1),
                    'height_dp': round(height * 160 / density, 1),
                })
                if args.suite == 'dimensions':
                    device.shell('am', 'start', '-n', ACTIVITY)
                    phases = {'layout': lambda: verify_dimensions(device, density, width)}
                elif args.suite == 'performance':
                    phases = {}
                else:
                    start_times = [device.start() for _ in range(args.starts)]
                    result.update({'cold_start_ms': start_times,
                                   'cold_start_median_ms': statistics.median(start_times)})
                    phases = {
                        'navigation_targets_dp': lambda: verify_navigation(device, density),
                        'home': lambda: verify_home(device, density),
                    }
                if args.suite in ('functional', 'complete'):
                    phases.update({'collection': lambda: verify_collection(device),
                                   'media': lambda: verify_media(device)})
                if args.suite in ('performance', 'complete'):
                    phases['stress'] = lambda: measure(device, args.rounds, args.warm)
                for phase, check in phases.items():
                    try:
                        result[phase] = check()
                    except (AssertionError, subprocess.SubprocessError, ET.ParseError) as error:
                        failed = True
                        result[phase] = {'error': str(error)}
                    print(f'  {phase}: {result[phase]}', file=sys.stderr, flush=True)
        except (AssertionError, subprocess.SubprocessError, ET.ParseError) as error:
            failed = True
            result['error'] = str(error)
            print(f'  {error}', file=sys.stderr, flush=True)
        if args.json:
            args.json.write_text(json.dumps(report, indent=2, ensure_ascii=False) + '\n', encoding='utf-8')
    print(json.dumps(report, indent=2, ensure_ascii=False))
    return int(failed)


if __name__ == '__main__':
    sys.exit(main())
