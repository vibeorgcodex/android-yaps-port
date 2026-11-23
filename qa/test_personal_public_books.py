import hashlib
import importlib.util
import json
from pathlib import Path
import sys
import tempfile
import unittest

from PIL import Image

BASE = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(BASE / 'scripts'))
from personal_snapshot import create_bundle, import_snapshot, unpack_bundle

spec = importlib.util.spec_from_file_location('builder', BASE / 'scripts/build-personal.py')
builder = importlib.util.module_from_spec(spec)
spec.loader.exec_module(builder)


class PublicBooksTransfer(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.base = Path(temp.name)
        self.root = self.base / 'public_books'
        covers = self.root / 'covers'
        covers.mkdir(parents=True)
        figure = self.base / 'cover.png'
        Image.new('RGB', (32, 42), (48, 94, 174)).save(figure)
        name = hashlib.sha256(figure.read_bytes()).hexdigest() + '.png'
        figure.rename(covers / name)
        self.cover = covers / name
        book = {'id': 'bookmate-a', 'type': 'book', 'title': 'Книга', 'subtitle': 'Автор',
                'authors': ['Автор'], 'readers': [], 'image': 'asset:///public_books/covers/' + name}
        audio = dict(book, type='audiobook', readers=['Чтец'])
        self.catalog = {'mode': 'anonymous', 'schemaVersion': 1, 'language': 'ru', 'coverage': {
            'complete': False, 'reasons': ['pagination_contract_unresolved']},
            'items': [book, audio], 'shelves': [{'title': 'Редакторская полка', 'showcase': ['ru','main','mixed'],
            'section': 's1', 'items': ['book:bookmate-a', 'audiobook:bookmate-a', 'book:bookmate-a']}]}

    def prepare(self, allow=False):
        (self.root / 'catalog.json').write_text(json.dumps(self.catalog))
        return builder.prepare('81', {}, self.base / 'prepared', allow_missing_media=allow, public_books=self.root)

    def test_anonymous_only_public_placements_survive_zip_offline(self):
        folder, info = self.prepare()
        self.assertEqual(info['asset_files'], 1)
        archive = create_bundle(folder / 'assets', self.base / 'pack.zip', '81')
        self.cover.unlink()
        moved = unpack_bundle(archive, self.base, '81')
        rebuilt, _ = import_snapshot(moved, '81', self.base / 'other')
        data = json.loads((rebuilt / 'assets/personal/catalog.json').read_bytes())
        self.assertEqual(data['shelves'], dict.fromkeys(builder.SHELVES, []))
        public = data['publicBookShowcase']
        self.assertEqual(public['shelves'], self.catalog['shelves'])
        self.assertEqual(public['coverage'], self.catalog['coverage'])
        self.assertEqual(public['items'][0]['image'], public['items'][1]['image'])
        self.assertTrue(public['items'][0]['image'].startswith('asset:///personal/assets/'))
        self.assertEqual(public['items'][1]['readers'], ['Чтец'])

    def test_replacing_public_snapshot_preserves_owner_data_and_drops_unreferenced_old_covers(self):
        from personal_public_books import add_to_snapshot
        owner = self.base / 'kinopoisk.json'
        owner.write_text(json.dumps({'ownerUid': '81', 'shelves': [{'title': 'Моя полка', 'items': [
            {'type': 'movie', 'id': 33, 'title': 'Личный фильм', 'image': 'personal.png'}]}]}))
        Image.new('RGB', (16, 16), (5, 12, 99)).save(self.base / 'personal.png')
        initial, _ = builder.prepare('81', {'kinopoisk': str(owner)}, self.base / 'prepared')
        (self.root / 'catalog.json').write_text(json.dumps(self.catalog))
        first, _ = add_to_snapshot(initial, '81', self.base / 'prepared', self.root, False)
        for item in self.catalog['items']:
            item.pop('image', None)
        (self.root / 'catalog.json').write_text(json.dumps(self.catalog))
        second, _ = add_to_snapshot(first, '81', self.base / 'prepared', self.root, False)
        catalog = json.loads((second / 'assets/personal/catalog.json').read_bytes())
        self.assertEqual(catalog['shelves']['cinema'][0]['items'][0]['title'], 'Личный фильм')
        self.assertEqual(len(list((second / 'assets/personal/assets').iterdir())), 1)
        self.assertEqual(len(list((first / 'assets/personal/assets').iterdir())), 2)
        self.assertNotEqual(initial, first)
        self.assertNotEqual(first, second)

    def test_missing_owner_or_anonymous_art_cannot_impersonate_verified_media(self):
        self.cover.unlink()
        with self.assertRaises(ValueError):
            self.prepare()
        _, report = self.prepare(allow=True)
        self.assertEqual(report['availability'], {'missingMedia': {'publicBooks': {'image': 1}}})
        self.catalog['mode'] = 'personal'
        with self.assertRaises(ValueError):
            self.prepare(allow=True)

    def test_tampered_cover_and_dangling_placement_fail(self):
        Image.new('RGB', (32,42), (0, 0, 1)).save(self.cover)
        with self.assertRaisesRegex(ValueError, 'hash mismatch'):
            self.prepare()
        self.catalog['items'][0].pop('image')
        self.catalog['items'][1].pop('image')
        self.catalog['shelves'][0]['items'].append('book:missing')
        with self.assertRaisesRegex(ValueError, 'placement'):
            self.prepare()

if __name__ == '__main__':
    unittest.main()
