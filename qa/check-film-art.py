#!/usr/bin/env python3
"""Check the offline cold-start film cards, their source records and their visual diversity."""
import csv
import hashlib
import itertools
import json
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
    films = json.loads((ASSETS / 'discovery.json').read_text())['movies']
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
    for key in ('kp-326', 'kp-435', 'kp-301', 'kp-2213'):
        assert key in packaged_ids and key in records, 'Missing poster on a referenced film: ' + key
    nearest = min((a ^ b).bit_count() for a, b in itertools.combinations(hashes, 2))
    assert nearest > 4 and min(entropies) > 2, 'Repeated illustration or blank placeholder in catalogue'
    print(f'Offline cinema: {len(films)} starter titles, {len(top)} ranked titles, {len(art)} individually sourced posters; '
          f'minimum luma entropy {min(entropies):.2f} bits, '
          f'minimum pairwise 64-bit dHash distance {nearest}')


if __name__ == '__main__':
    main()
