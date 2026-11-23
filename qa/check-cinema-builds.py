#!/usr/bin/env python3
"""Compare the inputs and compiled renderer behind recorded cinema promo frames across two APKs."""
import argparse
import csv
import hashlib
import json
import subprocess
import tempfile
import zipfile
from pathlib import Path


def digest(data):
    return hashlib.sha256(data).hexdigest()


def apk_inputs(path):
    with zipfile.ZipFile(path) as apk:
        table = apk.read('assets/cinema-promo.tsv').decode().splitlines()
        promos = list(csv.reader(table, delimiter='\t'))
        ids = {film for film, _, _, _ in promos}
        index = {}
        for name in ('index', 'reference', 'collection', 'home-albums', 'films', 'promo', 'open', 'poetry'):
            encoded = apk.read(f'assets/ios_visual/{name}.tsv').decode().splitlines()
            for key, file, density in csv.reader(encoded, delimiter='\t'):
                index.setdefault(key, (file, density))
        inputs = {}
        for _, scene, logo, _ in promos:
            for key in (scene, logo):
                file, density = index[key]
                inputs[key] = [file, density, digest(apk.read('assets/ios_visual/' + file))]
        for name in ('assets/cinema-promo.tsv', 'assets/cinema-shelves.json', 'assets/discovery.json',
                     'assets/ios_visual/fonts/ys_text_bold.ttf', 'assets/ios_visual/fonts/ys_text_medium.ttf'):
            inputs[name] = digest(apk.read(name))
        for name in ('iconPlay', 'iconBookmark', 'iconBookmarkFilled'):
            file, density = index[name]
            inputs[name] = [file, density, digest(apk.read('assets/ios_visual/' + file))]
        films = [item for item in json.loads(apk.read('assets/catalog.json'))['items'] if item['id'] in ids]
        inputs['catalog promo entries'] = digest(json.dumps(films, ensure_ascii=False, sort_keys=True).encode())
        return inputs


def dex(path, dest, classpath):
    name = 'com.android.tools.smali.baksmali.Main'
    subprocess.run(['java', '-Xmx320m', '-cp', str(classpath), name, 'disassemble',
                    '-j', '1', '-o', str(dest), str(path)], check=True)
    folder = dest / 'org/vibeorg/yaps'
    families = ('ServiceView', 'ServiceSwipeStrip', 'MaskFrame', 'CinemaFeed', 'CinemaPromoArtwork',
                'CinemaRequests', 'Catalog', 'IosAssets', 'ArtworkColor', 'BackdropSource')
    return {p.name: digest(p.read_bytes()) for p in sorted(folder.glob('*.smali'))
            if p.stem.split('$')[0] in families}


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('recorded_apk', type=Path)
    cli.add_argument('candidate_apk', type=Path)
    cli.add_argument('--frames', required=True, type=Path, help='Report generated with --captures by check-cinema-promos.py')
    cli.add_argument('--classpath', required=True, type=Path, help='Android SDK cmdline-tools lib/apkanalyzer-classpath.jar')
    cli.add_argument('--output', required=True, type=Path)
    args = cli.parse_args()
    old, new = args.recorded_apk, args.candidate_apk
    old_sha, new_sha = (digest(p.read_bytes()) for p in (old, new))
    evidence = json.loads(args.frames.read_text())
    if evidence.get('apk_sha256') != old_sha or len({f['film'] for f in evidence['frames']}) != 6:
        raise ValueError('Recorded SHA or number of registered film frames does not match source')
    left, right = (apk_inputs(p) for p in (old, new))
    with tempfile.TemporaryDirectory() as tmp:
        before, after = (dex(p, Path(tmp) / str(i), args.classpath) for i, p in enumerate((old, new)))
    different_inputs = sorted(k for k in set(left) | set(right) if left.get(k) != right.get(k))
    different_classes = sorted(k for k in set(before) | set(after) if before.get(k) != after.get(k))
    report = {'recorded_apk_sha256': old_sha, 'candidate_apk_sha256': new_sha,
              'frame_report_sha256': digest(args.frames.read_bytes()), 'art_sources': left,
              'compiled_class_count': len(before), 'compiled_families': sorted({k.split('$')[0].split('.')[0] for k in before}),
              'canonical_smali_set_sha256': digest(json.dumps(before, sort_keys=True).encode()),
              'class_representation': 'baksmali of DEX including registers, symbolic operands and debug line numbers',
              'changed_asset_keys': different_inputs, 'changed_classes': different_classes,
              'matches_captured_renderer': bool(before) and not (different_inputs or different_classes)}
    args.output.write_text(json.dumps(report, indent=2, ensure_ascii=False) + '\n')
    if not report['matches_captured_renderer']:
        raise ValueError(f'Recorded and candidate promo pipelines differ: {different_inputs}, {different_classes}')


if __name__ == '__main__':
    main()
