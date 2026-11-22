#!/usr/bin/env python3
"""Share a Kinopoisk film, then open its recommendation through the ordinary Android Home feed."""
import argparse
import hashlib
import json
import os
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path

from android_smoke import ACTIVITY, PACKAGE, Device, bounds

LINK = 'https://www.kinopoisk.ru/film/326/'
FILM = 'Побег из Шоушенка'
HEADING = f'Похоже на «{FILM}»'
RECOMMENDATION = 'Зеленая миля'


def normalized(text):
    return text.casefold().replace('ё', 'е').strip()


def labels(node):
    return [node.get(field) for field in ('text', 'content-desc') if node.get(field)]


def find(nodes, title):
    return next((node for node in nodes if any(normalized(value) == normalized(title)
                                                for value in labels(node))), None)


def frame(node):
    return {'label': labels(node)[0], 'bounds_px': list(bounds(node)), 'resource_id': node.get('resource-id', '')}


def snapshot(device):
    for attempt in range(5):
        try:
            nodes = device.dump()
            if nodes:
                return nodes
        except (subprocess.SubprocessError, ET.ParseError):
            if attempt == 4:
                raise
        time.sleep(.4)
    raise AssertionError('No accessible views in the foreground application')


def start(device, action, *extras):
    result = device.shell('am', 'start', '-W', '-a', action, '--es', 'qa_session', 'regression',
                          *extras, '-n', ACTIVITY)
    if 'Status: ok' not in result:
        raise RuntimeError(result)


def check(device, output, apk):
    installed = device.shell('pm', 'path', PACKAGE).split('package:')[-1].strip()
    digest = device.shell('sha256sum', installed).split()[0]
    with apk.open('rb') as file:
        assert digest == hashlib.file_digest(file, 'sha256').hexdigest(), 'Installed base.apk differs'
    report = {'apk_sha256': digest, 'sdk': int(device.shell('getprop', 'ro.build.version.sdk')),
              'account': 'isolated regression profile', 'capture_fixture': False,
              'input': {'action': 'android.intent.action.SEND', 'mime': 'text/plain', 'extra_text': LINK}}
    with device.displays() as select:
        w, h, density = select('reference')
        report['window'] = {'width_px': w, 'height_px': h, 'density_dpi': density}
        device.shell('am', 'force-stop', PACKAGE)
        start(device, 'android.intent.action.MAIN')
        device.wait(PACKAGE + ':id/tab_home', 'resource-id', timeout=35)
        for _ in range(10):
            nodes = snapshot(device)
            assert find(nodes, HEADING) is None, 'This test account already has the personal shelf'
            ordinary = find(nodes, 'Кино для вас')
            if ordinary is not None:
                break
            device.shell('input', 'swipe', w // 2, int(h * .72), w // 2, int(h * .52), 330)
            time.sleep(.4)
        else:
            raise AssertionError('The ordinary film shelf was missing before the share')
        report['before_share'] = {'first_cinema_shelf': frame(ordinary), 'personal_heading_present': False}

        device.tab('Главная')
        start(device, report['input']['action'], '-t', 'text/plain', '--es', 'android.intent.extra.TEXT', LINK)
        dialog = device.wait('Добавить в «Моё»?', timeout=35)
        message = next((node for node in snapshot(device) if any(FILM in value and LINK in value
                                                                 for value in labels(node))), None)
        assert message is not None, 'Confirmation omitted the canonical title or URL'
        report['confirmation'] = {'title': frame(dialog), 'item': frame(message)}
        button = device.wait('android:id/button1', 'resource-id', clickable=True, timeout=20)
        assert normalized(button.get('text', '')) == 'добавить'
        device.tap_node(button)
        device.tab('Главная')

        for step in range(12):
            nodes = snapshot(device)
            heading, movie = find(nodes, HEADING), find(nodes, RECOMMENDATION)
            if heading is not None and movie is not None:
                if bounds(heading)[1] <= bounds(movie)[1] < h * .68:
                    break
            device.shell('input', 'swipe', w // 2, int(h * .72), w // 2, int(h * .53), 330)
            time.sleep(.4)
        else:
            raise AssertionError('The shared film did not lead to the visible recommendation')
        report['recommendation'] = {'heading': frame(heading), 'distinct_film': frame(movie),
                                    'vertical_swipes': step}
        credit = next((node for node in nodes if any('Из вашего списка Кинопоиска' in value
                                                     for value in labels(node))), None)
        if credit is not None:
            report['recommendation']['basis'] = frame(credit)
        # SurfaceFlinger may capture a physical framebuffer larger than the logical window.
        image = subprocess.check_output([*device.prefix, 'exec-out', 'screencap', '-p'], timeout=30)
        left, top, right, bottom = bounds(movie)
        device.shell('input', 'tap', (left + right) // 2, max(top + 2, min((top + bottom) // 2, int(h * .72))))
        device.wait('Закрыть', timeout=30)
        title = device.wait(PACKAGE + ':id/detail_toolbar_title', 'resource-id', timeout=30)
        assert normalized(title.get('text', '')) == normalized(RECOMMENDATION), 'Unexpected film detail title'
        report['opened_recommendation'] = frame(title)
    output.mkdir(parents=True, exist_ok=True)
    image_file = output / 'shared-film-home.png'
    image_file.write_bytes(image)
    report['screenshot'] = {'file': image_file.name, 'sha256': hashlib.sha256(image).hexdigest()}
    report['status'] = 'passed'
    (output / 'shared-film-home.json').write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n')
    print('PASS', HEADING, '→', title.get('text') or title.get('content-desc'))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--adb', default=os.environ.get('ADB', 'adb'))
    parser.add_argument('--serial', default=os.environ.get('ANDROID_SERIAL'))
    parser.add_argument('--apk', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    options = parser.parse_args()
    check(Device(options.adb, options.serial), options.output, options.apk)
