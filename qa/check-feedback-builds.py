#!/usr/bin/env python3
"""Compare the shipped Home reaction renderer with an APK that passed its four screen checks."""
import argparse
import csv
from apk_artwork import asset_aliases
import hashlib
import json
import re
import tempfile
import zipfile
from pathlib import Path

from android_dex import disassemble


def digest(data):
    return hashlib.sha256(data).hexdigest()


def inputs(apk, output, classpath):
    folder = disassemble(apk, output, classpath)
    families = {'HomeView', 'HomeReactionButton', 'HomePolicy', 'HomeMusicCaption', 'PromoReceipt',
                'PromoFeedbackCopy', 'BackdropSource', 'IosAssets'}
    result = {f'dex/{p.name}': digest(p.read_bytes()) for p in folder.glob('*.smali')
              if p.stem.split('$')[0] in families}
    for name in families:
        if f'dex/{name}.smali' not in result:
            raise ValueError(f'Missing class {name} in {apk.name}')
    # Surrounding Activity and developer settings can change. Compare the actual methods Home calls.
    methods = {'DeveloperMenuView': ('plusReactions', 'settings'),
               'MainActivity': ('toggleSaved', 'isSaved', 'sessionPreferences', 'isDemoMode')}
    for name, required in methods.items():
        cls = (folder / (name + '.smali')).read_text()
        for method in required:
            bodies = re.findall(r'^\.method (?:[^\n]* )?' + method + r'\([^\n]+\n.*?^\.end method', cls, re.S | re.M)
            if len(bodies) != 1:
                raise ValueError(f'{name}.{method}: found {len(bodies)} DEX methods')
            code = [line.rstrip() for line in bodies[0].splitlines()
                    if not re.match(r'^\s*\.(line|local|end local|restart local)\b', line) and line.strip()]
            result[f'dex/{name}.{method}'] = digest('\n'.join(code).encode())
    icons = {'iconAdd', 'iconCross', 'promoLike', 'promoLikeFilled', 'promoDislike', 'promoSaveBook',
             'promoSaveMovie', 'promoSaveMovieFilled', 'promoSaveMusic', 'promoSaveMusicFilled'}
    with zipfile.ZipFile(apk) as z:
        aliases = asset_aliases(z)
        for table in ('index', 'reference', 'collection', 'home-albums', 'films', 'promo', 'open', 'poetry'):
            for key, file, density in csv.reader(z.read(f'assets/ios_visual/{table}.tsv').decode().splitlines(), delimiter='\t'):
                if key in icons:
                    result.setdefault(f'icon/{key}', [file, density, digest(z.read('assets/' + aliases.get('ios_visual/' + file, 'ios_visual/' + file)))])
        for key in icons:
            if 'icon/' + key not in result:
                raise ValueError(f'Missing icon {key}')
        result['font/ys_text_bold.ttf'] = digest(z.read('assets/ios_visual/fonts/ys_text_bold.ttf'))
    return result


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('recorded_apk', type=Path)
    cli.add_argument('candidate_apk', type=Path)
    cli.add_argument('--matrix', required=True, type=Path)
    cli.add_argument('--classpath', required=True, type=Path)
    cli.add_argument('--output', required=True, type=Path)
    args = cli.parse_args()
    matrix = json.loads(args.matrix.read_text())
    old_sha = digest(args.recorded_apk.read_bytes())
    expected = {f'{size}-feedback-{action}' for size in ('reference', 'compact') for action in ('save', 'like')}
    cases = {r['name'] for r in matrix['tests'] if r['pass'] and r.get('screenshots')}
    if matrix['status'] != 'passed' or matrix['artifacts'][0]['installed_sha256'] != old_sha or cases != expected:
        raise ValueError('Source APK does not match four successful recorded feedback transitions')
    with tempfile.TemporaryDirectory() as temp:
        a, b = (inputs(p, Path(temp) / str(i), args.classpath)
                for i, p in enumerate((args.recorded_apk, args.candidate_apk)))
    changes = sorted(k for k in set(a) | set(b) if a.get(k) != b.get(k))
    report = {'recorded_apk_sha256': old_sha, 'candidate_apk_sha256': digest(args.candidate_apk.read_bytes()),
              'four_case_matrix_sha256': digest(args.matrix.read_bytes()), 'recorded_cases': sorted(cases),
              'input_hashes': a, 'changed_inputs': changes, 'matches_recorded_feedback_renderer': not changes,
              'dex_comparison': 'Full class smali for Home and named dependencies; external method bodies exclude debug line/local records.'}
    args.output.write_text(json.dumps(report, indent=2, ensure_ascii=False, sort_keys=True) + '\n')
    if changes:
        raise ValueError(f'Feedback inputs differ: {changes}')


if __name__ == '__main__':
    main()
