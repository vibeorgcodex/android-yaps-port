#!/usr/bin/env python3
"""Exercise a side-by-side demo APK update with real user data and normal launch intents."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import time
from uuid import uuid4
from zipfile import ZipFile

from android_smoke import Device
from android_views import parse_views
from preset_checks import (FULL_TABS, PRESETS, SEGMENTS, button, digest, installed_digest, labels,
                           package_tool, screenshot, state, tap, ui)

DEMOS = {key: value for key, value in PRESETS.items() if key != 'standard'}
LUMEN = 'Люмен, меню разработчика'
EXIT = 'Выйти из деморежима'
PERSONAL = 'Джет Ли Виноградов'
ANONYMOUS = 'Пользователь'
INTENT = ('-a', 'android.intent.action.MAIN', '-c', 'android.intent.category.LAUNCHER')


def manifest(tool, apk, package):
    output = subprocess.check_output([tool, 'dump', 'badging', apk], text=True)
    match = re.search(r"^package: name='([^']+)' versionCode='([^']+)' versionName='([^']+)'", output, re.M)
    if not match or match[1] != package:
        raise ValueError(f'{apk}: expected {package}')
    label = re.search(r"^application-label:'([^']+)'", output, re.M)
    icon = re.search(r"^application-icon-\d+:'([^']+)'", output, re.M)
    with ZipFile(apk) as archive:
        icon_hash = hashlib.sha256(archive.read(icon[1])).hexdigest() if icon else ''
    return dict(package=package, version_code=int(match[2]), version=match[3], sha256=digest(apk),
                label=label[1] if label else '', icon=icon[1] if icon else '', icon_sha256=icon_hash)


def package_identity(device):
    data = device.shell('dumpsys', 'package', device.package)
    first = re.search(r'\bfirstInstallTime=(.+)', data)
    uid = re.search(r'\b(?:userId|appId)=(\d+)', data)
    if not first or not uid:
        raise AssertionError(f'Cannot establish original installation for {device.package}')
    return {'first_install_time': first[1].strip(), 'uid': uid[1]}


def launch(device, user):
    component = device.shell('cmd', 'package', 'resolve-activity', '--brief', '--user', user,
                             *INTENT, device.package).splitlines()[-1]
    if not component.startswith(device.package + '/'):
        raise AssertionError(f'Unexpected launcher for {device.package}: {component}')
    # Launcher3 uses NEW_TASK | RESET_TASK_IF_NEEDED when resuming the existing task.
    output = device.run('shell', 'am', 'start', '--user', user, '-W', '-f', '0x10200000',
                        *INTENT, '-n', component, timeout=100)
    if 'Status: ok' not in output and 'Status: timeout' not in output:
        raise AssertionError(output)
    return output


def profile(device, expected, folder=None, name=None):
    def profile_open(tree):
        return 'Настройки' in labels(tree) and bool({PERSONAL, ANONYMOUS} & labels(tree))
    nodes = ui(device, lambda tree: profile_open(tree) or button(tree, 'Профиль') is not None,
               'Visible Home profile button or existing Profile')
    if not profile_open(nodes):
        device.tap_node(button(nodes, 'Профиль'))
        nodes = ui(device, profile_open, 'Actual profile identity')
    if expected not in labels(nodes):
        raise AssertionError(f'{device.package} opened {sorted({PERSONAL, ANONYMOUS} & labels(nodes))}, expected {expected}')
    if folder is not None:
        screenshot(device, folder, name)
    return expected


def menu(device):
    tap(device, LUMEN)
    nodes = ui(device, lambda tree: bool({'Развернуть девменю', 'Свернуть девменю'} & labels(tree)), 'Developer sheet')
    def controls_visible(tree):
        return ((button(tree, EXIT) is not None and SEGMENTS <= labels(tree)) or FULL_TABS <= labels(tree))
    if controls_visible(nodes):
        return nodes
    if button(nodes, 'Развернуть девменю') is not None:
        device.tap_node(button(nodes, 'Развернуть девменю'))
    return ui(device, controls_visible, 'Developer mode controls')


def home_back(device):
    device.shell('input', 'keyevent', 'KEYCODE_BACK')
    ui(device, lambda tree: button(tree, LUMEN) is not None, 'Home after Back')


def prepare(device, user, apk, row, folder):
    if not state(device, user):
        if 'Success' not in device.run('install', '--no-streaming', '--user', user, apk, timeout=240):
            raise AssertionError('Could not install predecessor')
    row['original_install'] = package_identity(device)
    row['previous_installed_sha256'] = installed_digest(device, user)
    if row['previous_installed_sha256'] != row['previous']['sha256']:
        raise AssertionError(f'{device.package} already has a different APK; use a dedicated emulator with the predecessor installed')
    device.shell('am', 'force-stop', device.package)
    launch(device, user)
    nodes = menu(device)
    if button(nodes, EXIT) is None:
        device.tap_node(button(nodes, 'Общее'))
        tap(device, 'Демо-режим')
        nodes = menu(device)
    device.tap_node(button(nodes, EXIT))
    row['explicit_exit_on_previous'] = profile(device, PERSONAL)
    device.shell('am', 'force-stop', device.package)
    row['previous_cold_launch'] = launch(device, user)
    row['previous_cold_profile'] = profile(device, PERSONAL, folder, 'previous-cold-profile')
    device.shell('input', 'keyevent', 'KEYCODE_HOME')
    row['prepared'] = True


def copy_to_downloads(device, apk, stem):
    # MediaStore gives the system installer a grantable content URI for this single APK.
    filename = f'yaps-qa-{stem}-{uuid4().hex}.apk'
    downloads = 'content://media/external/downloads'
    device.shell('content', 'insert', '--uri', downloads, '--bind', '_display_name:s:' + filename,
                 '--bind', 'mime_type:s:application/vnd.android.package-archive', '--bind', 'relative_path:s:Download/')
    lookup = device.shell(f'''content query --uri {downloads} --projection _id --where "_display_name='{filename}'"''')
    match = re.search(r'\b_id=(\d+)', lookup)
    if not match:
        raise AssertionError(f'Cannot stage APK in system Downloads: {lookup}')
    uri = downloads + '/' + match[1]
    with apk.open('rb') as source:
        write = subprocess.run(device.prefix + ['shell', '-T', 'content', 'write', '--uri', uri], stdin=source,
                               capture_output=True, text=False, timeout=180, check=True)
    if write.stderr:
        raise AssertionError(write.stderr.decode(errors='replace'))
    return uri


def installer_open(device, user, apk, folder, uri=None):
    # The real Files app supplies its own source identity to Package Installer.
    # A direct shell VIEW intent is rejected on AOSP 12 (REQUEST_INSTALL_PACKAGES).
    staged_here = uri is None
    uri = uri or copy_to_downloads(device, apk, 'demo-plus')
    if not re.fullmatch(r'content://media/external/downloads/\d+', uri):
        raise AssertionError('Installer staging must use a single MediaStore Downloads item')
    try:
        remote_digest = device.run('shell', f'content read --uri {uri} | sha256sum', timeout=180).split()[0]
        if remote_digest != digest(apk):
            raise AssertionError('The installer would receive different bytes than the verified APK')
        metadata = device.shell('content', 'query', '--uri', uri, '--projection', '_display_name')
        filename = re.search(r'\b_display_name=(.+)', metadata)[1].strip()
        intent = ('-a', 'android.intent.action.VIEW', '-d',
                  'content://com.android.externalstorage.documents/document/primary%3ADownload',
                  '-t', 'vnd.android.document/directory')
        source = device.shell('cmd', 'package', 'resolve-activity', '--brief', *intent).splitlines()[-1]
        files = Device(device.prefix[0], device.prefix[-1], source.partition('/')[0])
        device.run('shell', 'am', 'start', '--user', user, '-f', '0x10000000', *intent, timeout=100)
        def source_file(nodes):
            names = {filename, filename.removesuffix('.apk')}
            return next((n for n in nodes if names.intersection((n.get('text'), n.get('content-desc')))), None)
        nodes = ui(files, lambda tree: source_file(tree) is not None, 'APK in the system Downloads list', 45)
        screenshot(files, folder, 'android-downloads-source')
        files.tap_node(source_file(nodes))
        installer_intent = ('-a', 'android.intent.action.VIEW', '-d', uri,
                            '-t', 'application/vnd.android.package-archive')
        component = device.shell('cmd', 'package', 'resolve-activity', '--brief', *installer_intent).splitlines()[-1]
        installer = Device(device.prefix[0], device.prefix[-1], component.partition('/')[0])
        def system_button(words, timeout):
            def target(nodes):
                return next((n for n in nodes if n.get('clickable') == 'true' and n.get('enabled') == 'true'
                             and n.get('text', '').casefold() in words), None)
            def source_blocked(tree):
                return any('not allowed' in label.casefold() or 'запрещена установка' in label.casefold()
                           for label in labels(tree))
            nodes = ui(installer, lambda tree: target(tree) is not None or source_blocked(tree),
                       'Installer ' + '/'.join(sorted(words)), timeout)
            if target(nodes) is None:
                raise AssertionError('System Files is not an allowed package installation source: ' + str(sorted(labels(nodes))))
            return target(nodes)
        confirm = system_button({'install', 'update', 'установить', 'обновить'}, 35)
        installer.tap_node(confirm)
        open_button = system_button({'open', 'открыть'}, 170)
        screenshot(installer, folder, 'android-installer-open')
        installer.tap_node(open_button)
        return {'source': source, 'component': component, 'confirmation': confirm.get('text'), 'open': open_button.get('text')}
    finally:
        if staged_here:
            device.shell('content', 'delete', '--uri', uri)


def recent_state(device):
    deadline = time.monotonic() + 90
    while time.monotonic() < deadline:
        hierarchy = device.run('shell', 'dumpsys', 'activity', 'top', timeout=90)
        views = parse_views(hierarchy, device.package)
        if {'home_lumen', 'promo_pager'} <= set(views):
            return {'recent_row', 'recent_first_art'} <= set(views)
        time.sleep(.3)
    raise AssertionError('Home hierarchy did not contain the mix')


def verify(device, user, apk, version, row, folder, preset):
    if version['version_code'] <= row['previous']['version_code']:
        raise AssertionError('The update must advance versionCode')
    prefix = 'Демо ➕' if preset == 'demo-plus' else 'Демо 👍'
    if not version['label'].startswith(prefix):
        raise AssertionError(f'Launcher label does not distinguish this preset up front: {version["label"]}')
    installed = installed_digest(device, user)
    if package_identity(device) != row['original_install']:
        raise AssertionError('Original installation identity has changed')
    if row.get('first_profile_after_update') == ANONYMOUS and installed == row.get('updated_installed_sha256') == version['sha256']:
        # The first launch already reached its photographed profile. Resume only the remaining
        # visual checks when SurfaceFlinger or a view dump was busy on a slow test device.
        device.shell('am', 'force-stop', device.package)
        launch(device, user)
    else:
        if installed == row['previous_installed_sha256']:
            row['release'] = version
            result = device.run('install', '--no-streaming', '--user', user, '-r', apk, timeout=240)
            if 'Success' not in result:
                raise AssertionError(result)
            row['updated_launcher'] = launch(device, user)
        elif installed != version['sha256'] or row.get('release') != version or not row.get('updated_launcher'):
            raise AssertionError('No recorded in-place update and launcher intent for these installed bytes')
        row['first_profile_after_update'] = profile(device, ANONYMOUS, folder, 'updated-profile')
        row['updated_installed_sha256'] = installed_digest(device, user)
        row['updated_install'] = package_identity(device)
        if row['updated_installed_sha256'] != version['sha256'] or row['updated_install'] != row['original_install']:
            raise AssertionError('Installed APK identity, original install time or UID mismatched after the update')
        home_back(device)
    if recent_state(device):
        raise AssertionError('Personal history leaked into the newly selected demo')
    row['fresh_demo_recent'] = False
    nodes = menu(device)
    selected = [name for name in SEGMENTS if button(nodes, name) is not None and button(nodes, name).get('selected') == 'true']
    expected = '❌➕' if preset == 'demo-plus' else '👎🏻👍'
    if selected != [expected]:
        raise AssertionError(f'Unexpected startup segment: {selected}')
    row['reactions'] = expected
    row['upgrade_passed'] = True
    device.shell('input', 'keyevent', 'KEYCODE_BACK')
    device.shell('input', 'keyevent', 'KEYCODE_HOME')


def lifecycle(device, user, row, folder, preset, resume=False):
    waiting_for_exit_profile = (resume and preset == 'demo-likes' and (row.get('exit_requested') or row.get('error', '').startswith('Visible Home profile button')))
    if not waiting_for_exit_profile:
        device.shell('am', 'force-stop', device.package)
        launch(device, user)
        nodes = menu(device)
    else:
        # After a system ANR dialog the earlier tap has already switched the live activity.
        # Read that personal profile before stopping the process, preserving the tested transition.
        row.setdefault('previous_attempts', []).append(row.pop('error'))
    if preset == 'demo-plus':
        # A warm resume must keep the temporary personal profile and its open route.
        device.tap_node(button(nodes, EXIT))
        row['temporary_exit_profile'] = profile(device, PERSONAL)
        prior_pid = device.shell('pidof', device.package)
        device.shell('input', 'keyevent', 'KEYCODE_HOME')
        launch(device, user)
        ui(device, lambda tree: PERSONAL in labels(tree) and 'Настройки' in labels(tree), 'Preserved personal profile on warm launcher resume')
        if not prior_pid or device.shell('pidof', device.package) != prior_pid:
            raise AssertionError('The process changed during the warm-resume test')
        row['warm_return_kept_personal_profile'] = True
        home_back(device)
        device.shell('input', 'keyevent', 'KEYCODE_BACK')
        ui(device, lambda tree: not tree, 'Back leaves the Home task')
        launch(device, user)
        row['after_root_back'] = profile(device, ANONYMOUS)
        home_back(device)
        nodes = menu(device)
        device.tap_node(button(nodes, 'Наполнить ПП'))
        device.shell('input', 'keyevent', 'KEYCODE_BACK')
        if not recent_state(device):
            raise AssertionError('Demo progress was not added')
        device.shell('am', 'force-stop', device.package)
        launch(device, user)
        if not recent_state(device):
            raise AssertionError('Active demo progress was lost at process restart')
        row['continued_demo_recents'] = True
        row['continued_demo_profile'] = profile(device, ANONYMOUS)
    else:
        if not waiting_for_exit_profile:
            device.tap_node(button(nodes, EXIT))
            row['exit_requested'] = True
        row['temporary_exit_profile'] = profile(device, PERSONAL)
        device.shell('am', 'force-stop', device.package)
        launch(device, user)
        row['after_process_restart'] = profile(device, ANONYMOUS, folder, 'after-exit-and-restart')
    device.shell('input', 'keyevent', 'KEYCODE_HOME')
    row['lifecycle_passed'] = True


def check_switch(device, user, release, folder, runs):
    installed = installed_digest(device, user)
    if installed != release['sha256']:
        raise AssertionError('Install the same signed demo APK before measuring the switch')
    folder.mkdir(parents=True, exist_ok=False)
    report = {'release': release, 'installed_sha256': installed, 'sdk': device.shell('getprop', 'ro.build.version.sdk'),
              'device': device.prefix[-1], 'runs': [], 'status': 'running'}

    def anrs():
        events = device.run('logcat', '-b', 'events', '-d', '-s', 'am_anr', timeout=90)
        return {line for line in events.splitlines() if ',' + device.package + ',' in line}

    try:
        for index in range(runs):
            row = {'run': index + 1}
            report['runs'].append(row)
            before = anrs()
            try:
                device.shell('am', 'force-stop', device.package)
                launch(device, user)
                nodes = menu(device)
                control = button(nodes, EXIT)
                if control is None:
                    raise AssertionError('Cold launch did not begin in demo')
                start = time.monotonic()
                device.tap_node(control)
                row['after_exit'] = profile(device, PERSONAL)
                row['tap_to_verified_profile_ms'] = round((time.monotonic() - start) * 1000)
                device.shell('am', 'force-stop', device.package)
                launch(device, user)
                row['after_relaunch'] = profile(device, ANONYMOUS)
            finally:
                row['new_app_not_responding_events'] = sorted(anrs() - before)
            if row['new_app_not_responding_events']:
                raise AssertionError('Android reported an ANR during the mode switch')
        report['status'] = 'passed'
    except (AssertionError, OSError, RuntimeError, subprocess.SubprocessError) as error:
        report.update(status='failed', error=str(error))
        screenshot(device, folder, 'failure')
        raise
    finally:
        (folder / 'matrix.json').write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('phase', choices=('prepare', 'verify', 'installer', 'switch'))
    parser.add_argument('--adb', default='adb')
    parser.add_argument('--aapt2')
    parser.add_argument('--installer-uri', help='reuse a previously staged MediaStore Downloads entry after byte verification')
    parser.add_argument('--serial', required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--only', choices=tuple(DEMOS), help='run just one preset and resume the other later')
    parser.add_argument('--resume', action='store_true', help='retry remaining checks on the recorded emulator')
    parser.add_argument('--runs', type=int, default=2, help='number of full switch, stop and relaunch cycles')
    for key in DEMOS:
        parser.add_argument('--' + key, type=Path, help='APK for the selected phase')
    args = parser.parse_args()
    control = Device(args.adb, args.serial)
    if not args.serial.startswith('emulator-') or control.run('shell', 'getprop', 'ro.kernel.qemu', timeout=100) != '1':
        raise RuntimeError('This test changes profile state. Select a dedicated emulator explicitly.')
    user = control.run('shell', 'am', 'get-current-user', timeout=100).strip()
    tool = package_tool(args.adb, args.aapt2)
    if args.phase == 'switch':
        selected = args.only or 'demo-likes'
        apk = getattr(args, selected.replace('-', '_'))
        if not apk or args.runs < 1:
            parser.error('switch needs its matching demo APK and a positive number of runs')
        package = DEMOS[selected]
        check_switch(Device(args.adb, args.serial, package), user, manifest(tool, apk, package), args.output, args.runs)
        return
    apks = {name: getattr(args, name.replace('-', '_')) for name in DEMOS}
    if not all(apks.values()):
        parser.error('provide both --demo-plus and --demo-likes')
    versions = {name: manifest(tool, apks[name], package) for name, package in DEMOS.items()}
    path = args.output / 'matrix.json'
    if args.phase == 'installer':
        report = json.loads(path.read_text())
        if (report['device'], report['user'], report['status']) != (args.serial, user, 'passed'):
            raise RuntimeError('Complete the two in-place upgrades on this emulator first.')
        device = Device(args.adb, args.serial, DEMOS['demo-plus'])
        folder = args.output / 'demo-plus'
        try:
            result = installer_open(device, user, apks['demo-plus'], folder, args.installer_uri)
            result['profile'] = profile(device, ANONYMOUS, folder, 'opened-from-installer')
            result['status'] = 'passed'
        except (AssertionError, OSError, RuntimeError, subprocess.SubprocessError) as error:
            screenshot(device, folder, 'installer-blocked')
            result = {'status': 'blocked', 'error': str(error)}
        (folder / 'system-installer.json').write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n')
        if result['status'] != 'passed':
            raise RuntimeError(result['error'])
        return
    if args.phase == 'prepare' and not args.resume:
        args.output.mkdir(parents=True, exist_ok=False)
        report = {'device': args.serial, 'user': user, 'sdk': control.shell('getprop', 'ro.build.version.sdk'),
                  'status': 'preparing', 'presets': {name: {'previous': versions[name]} for name in DEMOS}}
    else:
        report = json.loads(path.read_text())
        allowed = {'prepared'} if not args.resume else {'failed', 'prepared', 'preparing', 'verifying'}
        if (report['device'], report['user']) != (args.serial, user) or report['status'] not in allowed:
            raise RuntimeError('Use the same prepared emulator, Android user and report.')
    def save():
        tmp = path.with_suffix('.tmp')
        tmp.write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n')
        tmp.replace(path)
    report['status'] = 'preparing' if args.phase == 'prepare' else 'verifying'
    save()
    for preset, package in DEMOS.items():
        if args.only and preset != args.only:
            continue
        folder = args.output / preset
        folder.mkdir(exist_ok=True)
        device = Device(args.adb, args.serial, package)
        row = report['presets'][preset]
        if args.resume and row.get('prepared' if args.phase == 'prepare' else 'upgrade_passed'):
            continue
        if 'error' in row:
            row.setdefault('previous_attempts', []).append(row.pop('error'))
        try:
            if args.phase == 'prepare':
                prepare(device, user, apks[preset], row, folder)
            else:
                verify(device, user, apks[preset], versions[preset], row, folder, preset)
        except Exception as error:
            row['error'] = str(error)
            report['status'] = 'failed'
            save()
            try:
                screenshot(device, folder, args.phase + '-failure')
            except (AssertionError, OSError, subprocess.SubprocessError) as failure:
                row['capture_error'] = str(failure)
                save()
            raise
        save()
    complete = all(row.get('prepared' if args.phase == 'prepare' else 'upgrade_passed')
                   for row in report['presets'].values())
    if not complete:
        print(f'Partial results: {path}')
        return
    if args.phase == 'verify':
        for preset, package in DEMOS.items():
            row = report['presets'][preset]
            if row.get('lifecycle_passed'):
                continue
            try:
                lifecycle(Device(args.adb, args.serial, package), user, row, args.output / preset, preset, args.resume)
            except Exception as error:
                row['error'] = str(error)
                report['status'] = 'failed'
                save()
                raise
            save()
    report['status'] = 'prepared' if args.phase == 'prepare' else 'passed'
    save()
    print(f"{report['status']}: {path}")


if __name__ == '__main__':
    main()
