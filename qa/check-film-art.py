#!/usr/bin/env python3
"""Check the offline cold-start film cards, their source records and their visual diversity."""
import csv
import hashlib
import itertools
import json
import re
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'app/src/main/assets'
VISUALS = ASSETS / 'ios_visual'


def difference_hash(image):
    small = image.convert('L').resize((9, 8), Image.Resampling.LANCZOS)
    return sum((small.getpixel((x, y)) < small.getpixel((x + 1, y))) << (y * 8 + x)
               for x in range(8) for y in range(8))


def main():
    discovery = json.loads((ASSETS / 'discovery.json').read_text())
    films = discovery['movies']
    details = json.loads((ASSETS / 'film-details.json').read_text())
    with (ROOT / 'qa/film-art-sources.tsv').open() as stream:
        sources = {row['id']: row['image_source'] for row in csv.DictReader(stream, delimiter='\t')}
    with (VISUALS / 'films.tsv').open() as stream:
        art = {key: path for key, path, _ in csv.reader(stream, delimiter='\t')}
    # Verify every registered offline film, including the film-detail and recommendation shelves.
    records = json.loads((ASSETS / 'film-credits.json').read_text())
    packaged_ids = {'kp-' + key.removeprefix('filmArt') for key in art}
    assert packaged_ids == set(sources), 'Film art sources and registered images differ'
    shelves = json.loads((ASSETS / 'cinema-shelves.json').read_text())
    top = {film['id'] for film in shelves['top']}
    assert len(top) == 10 and top <= packaged_ids, f'Missing ranked artwork: {top - packaged_ids}'
    films_by_id = {film['id']: film for film in films}
    assert all(details[key]['directors'] and details[key]['actors'] for key in films_by_id)
    hashes = []
    entropies = []
    fingerprints = set()
    for key in sorted(packaged_ids):
        assert '/blob/' in sources[key], f'Missing versioned image source on {key}'
        image_path = VISUALS / art['filmArt' + key.removeprefix('kp-')]
        fingerprints.add(hashlib.sha256(image_path.read_bytes()).digest())
        with Image.open(image_path) as image:
            image.load()
            assert min(image.size) >= 112, f'Artwork is smaller than a shelf card on {key}'
            hashes.append(difference_hash(image))
            entropies.append(image.convert('L').entropy())
    assert len(films) == 10 and {film['id'] for film in films} <= packaged_ids
    assert len(fingerprints) == len(art), 'Two film IDs resolved to identical posters'
    items = json.loads((ASSETS / 'catalog.json').read_text())['items'] + films + discovery['editions']
    items = {item['type'] + ':' + item['id']: item for item in items}
    artwork_source = (ROOT / 'app/src/main/kotlin/org/vibeorg/yaps/IosAssets.kt').read_text()
    artwork_keys = artwork_source.split('when (item.id) {', 1)[1]
    overrides = {
        identifier: key
        for labels, key in re.findall(r'((?:"[^"\n]+"\s*,\s*)*"[^"\n]+")\s*->\s*\{\s*return "([^"]+)"', artwork_keys)
        for identifier in re.findall(r'"([^"]+)"', labels)
    }
    image_paths = {key: VISUALS / path for table in VISUALS.glob('*.tsv')
                   for key, path, _ in csv.reader(table.read_text().splitlines(), delimiter='\t')}
    sections = [row for row in discovery['shelves'] if row['tab'] == 2]
    for section in sections:
        posters = []
        for entry in section['items']:
            item = items[entry]
            image_key = item.get('image', '')
            if image_key.startswith('asset:'):
                image_key = image_key.removeprefix('asset:')
            else:
                image_key = overrides.get(item['id'], 'filmArt' + item['id'].removeprefix('kp-'))
            with Image.open(image_paths[image_key]) as image:
                assert min(image.size) >= 112 and image.convert('L').entropy() > 2, entry
                posters.append(difference_hash(image))
        assert len(set(posters)) == len(posters) >= 5, section['title']
    for key in ('kp-326', 'kp-435', 'kp-301', 'kp-2213'):
        assert key in packaged_ids and key in records, 'Missing poster on a referenced film: ' + key
    nearest = min((a ^ b).bit_count() for a, b in itertools.combinations(hashes, 2))
    assert nearest > 4 and min(entropies) > 2, 'Repeated illustration or blank placeholder in catalogue'
    print(f'Offline cinema: {len(films)} starter titles, {len(top)} ranked titles, {len(sections)} complete demo shelves, {len(art)} individually sourced posters; '
          f'minimum luma entropy {min(entropies):.2f} bits, '
          f'minimum pairwise 64-bit dHash distance {nearest}')


if __name__ == '__main__':
    main()
