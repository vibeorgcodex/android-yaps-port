#!/usr/bin/env python3
"""Capture the live reader, film and music player from the QA account at the iOS reference viewport."""
import argparse
import os
from pathlib import Path
import re
import sys

from android_smoke import Device, PACKAGE

FILES = ('reader-before', 'reader-after', 'video-playing', 'video-seek', 'player-playing', 'player-paused')


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--adb', default=os.getenv('ADB', 'adb'))
    cli.add_argument('--serial', default=os.getenv('ANDROID_SERIAL'))
    cli.add_argument('--output', type=Path, required=True)
    args = cli.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    transcript = args.output / 'media-frames.txt'
    if transcript.exists() or any((args.output / (name + '.png')).exists() for name in FILES):
        cli.error('output already contains media evidence')
    device = Device(args.adb, args.serial)
    with device.display('reference'):
        result = device.run('shell', 'am', 'instrument', '-w', '-r', '-e', 'scope', 'media-frames',
                            PACKAGE + '.test/' + PACKAGE + '.LibraryChecks', timeout=270)
        transcript.write_text(result + '\n', encoding='utf-8')
        location = re.search(r'(?m)^MEDIA_FRAME_DIR=(/[^\r\n]+/qa/media-frames-[0-9a-f-]+)$', result)
        completed = re.search(r'(?m)^PASS media-frames\b', result) and re.search(r'(?m)^INSTRUMENTATION_CODE: -1\s*$', result)
        if not location:
            raise SystemExit(f'No completed media capture, see {transcript}')
        available = set(device.shell('ls', location[1]).splitlines())
        for name in FILES:
            filename = name + '.png'
            if not completed and filename not in available:
                continue
            device.run('pull', location[1] + '/' + filename, args.output / filename)
        if not completed:
            for filename in sorted(available):
                if filename.endswith('-rejected.png') and filename.removesuffix('-rejected.png') in FILES:
                    device.run('pull', location[1] + '/' + filename, args.output / filename)
            raise SystemExit(f'Partial media capture, see {transcript}')
        print(result)
    return 0


if __name__ == '__main__':
    sys.exit(main())
