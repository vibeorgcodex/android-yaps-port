#!/usr/bin/env python3
"""Bundle programme listings and channel marks; no stream URLs are required."""
import argparse
import gzip
import io
import json
import re
import xml.etree.ElementTree as ET
from datetime import datetime
from pathlib import Path
from urllib.request import urlopen

ROOT = Path(__file__).resolve().parents[1] / 'app/src/main/assets/sports'
GUIDE = 'https://raw.githubusercontent.com/davidarny/ru-iptv-epg/{}/epg.xml.gz'
MARKS = 'https://raw.githubusercontent.com/tv-logo/tv-logos/main/countries/russia/'
CHANNELS = [('match-premier', 'match-premier'), ('kxl', 'khl'), ('match-arena', 'match-arena'),
            ('match-igra', 'match-igra'), ('match-boets', 'match-boets'),
            ('match-nash-sport', 'match-strana'), ('viasat-sport', 'viju-plus-sport')]


def stamp(value):
    return int(datetime.strptime(value, '%Y%m%d%H%M%S %z').timestamp())


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--ref', default='data', help='Public data branch or immutable EPG commit')
    parser.add_argument('--local-guide', type=Path)
    parser.add_argument('--marks', action='store_true', help='Refresh the seven locally bundled logos (Pillow)')
    args = parser.parse_args()
    source = GUIDE.format(args.ref)
    compressed = args.local_guide.read_bytes() if args.local_guide else urlopen(source, timeout=40).read()
    root = ET.fromstring(gzip.decompress(compressed))
    names = {c.get('id'): c.findtext('display-name') for c in root.iter('channel')}
    slots = {key: [] for key, _ in CHANNELS}
    for prog in root.iter('programme'):
        key = prog.get('channel')
        if key not in slots:
            continue
        title = re.sub(r'^[⋗►▶▫•\s]+', '', prog.findtext('title', '')).strip()
        if title and prog.get('stop'):
            start, end = stamp(prog.get('start')), stamp(prog.get('stop'))
            if end > start:
                slots[key].append([start, end, title])
    channels = []
    for key, logo in CHANNELS:
        entries = sorted(slots[key])
        if len(entries) < 5:
            raise ValueError('missing EPG for ' + key)
        image = f'channels/{logo}.webp'
        if args.marks:
            from PIL import Image
            mark = Image.open(io.BytesIO(urlopen(MARKS + logo + '-ru.png', timeout=15).read())).convert('RGBA')
            box = mark.getchannel('A').getbbox()
            if box:
                mark = mark.crop(box)
            mark.thumbnail((192, 96), Image.Resampling.LANCZOS)
            (ROOT / image).parent.mkdir(exist_ok=True)
            mark.save(ROOT / image, lossless=True)
        channels.append(dict(id=key, name=names[key], image=image, programmes=entries))
    doc = dict(source=source, channels=channels)
    path = ROOT / 'television.json'
    temp = path.with_suffix('.tmp')
    temp.write_text(json.dumps(doc, ensure_ascii=False, separators=(',', ':')) + '\n')
    temp.replace(path)
    print(sum(len(c['programmes']) for c in channels), 'programme slots;', len(channels), 'channels')


if __name__ == '__main__':
    main()
