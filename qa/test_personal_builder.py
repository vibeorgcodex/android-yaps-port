"""End-to-end checks for the offline snapshot boundary (Android UI runs separately)."""
import importlib.util
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'scripts'))
spec = importlib.util.spec_from_file_location('personal_builder', ROOT / 'scripts/build-personal.py')
builder = importlib.util.module_from_spec(spec)
spec.loader.exec_module(builder)


class PersonalBuilderTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.base = Path(tmp.name)
        self.out = self.base / 'out'
        Image.new('RGB', (20, 25), (24, 112, 242)).save(self.base / 'cover.png')
        self.source = self.base / 'cinema.json'
        self.movie = {'id': 11, 'type': 'movie', 'title': 'QA', 'image': 'cover.png'}
        self.export = {'ownerUid': '41', 'shelves': [{'title': 'First', 'items': [self.movie, self.movie]},
                                                       {'title': 'Empty', 'items': []}]}
        self.source.write_text(json.dumps(self.export))
        self.locations = {'kinopoisk': str(self.source)}

    def test_duplicate_and_empty_rows_survive_and_rebuild_is_idempotent(self):
        first, report = builder.prepare('41', self.locations, self.out)
        second, again = builder.prepare('41', self.locations, self.out)
        self.assertEqual((first, report), (second, again))
        manifest = json.loads((first / 'assets/personal/catalog.json').read_bytes())
        rows = manifest['shelves']['cinema']
        self.assertEqual([len(r['items']) for r in rows], [2, 0])
        uri = rows[0]['items'][0]['image']
        self.assertEqual(uri, rows[0]['items'][1]['image'])
        self.assertEqual((first / 'assets' / uri.removeprefix('asset:///')).read_bytes(),
                         (self.base / 'cover.png').read_bytes())
        self.assertEqual(report['asset_files'], 1)
        self.assertEqual(manifest['shelves']['music'], [])

    def test_failed_overwrite_preserves_the_previous_completed_snapshot(self):
        folder, _ = builder.prepare('41', self.locations, self.out)
        original = (folder / 'assets/personal/catalog.json').read_bytes()
        for wrong in ('42', ''):
            with self.assertRaises(ValueError):
                builder.prepare(wrong, self.locations, self.out)
        self.movie['image'] = 'missing.png'
        self.source.write_text(json.dumps(self.export))
        with self.assertRaises((ValueError, OSError, RuntimeError)):
            builder.prepare('41', self.locations, self.out)
        self.assertEqual(original, (folder / 'assets/personal/catalog.json').read_bytes())
        self.assertEqual([p for p in self.out.iterdir() if p.is_dir()], [folder])

    def test_zero_sources_does_not_create_a_personal_catalog(self):
        with self.assertRaisesRegex(ValueError, 'APK'):
            builder.prepare('41', {}, self.out)
        self.assertFalse(any(self.out.glob('*/assets/personal/catalog.json')))

    def test_explicit_empty_owner_export_has_no_seeded_content(self):
        self.source.write_text(json.dumps({'ownerUid': '41', 'shelves': []}))
        folder, report = builder.prepare('41', self.locations, self.out)
        data = json.loads((folder / 'assets/personal/catalog.json').read_bytes())
        self.assertEqual(data['shelves'], dict.fromkeys(builder.SHELVES, []))
        self.assertEqual(report['sources'], ['kinopoisk'])

    def test_partial_media_keeps_titles_and_records_only_unavailable_references(self):
        self.movie['image'] = 'absent.jpg'
        self.source.write_text(json.dumps(self.export))
        folder, report = builder.prepare('41', self.locations, self.out, allow_missing_media=True)
        data = json.loads((folder / 'assets/personal/catalog.json').read_bytes())
        self.assertEqual(report['availability'], {'missingMedia': {'kinopoisk': {'image': 1}}})
        self.assertEqual(data['shelves']['cinema'][0]['items'][0]['title'], 'QA')
        self.assertEqual(builder.coverage(data)['cinema'], {'distinct_items': 1, 'covers': 0, 'readable': 0, 'playable': 0})
        self.movie['image'] = 'broken.png'
        (self.base / 'broken.png').write_text('A document is not an image')
        self.source.write_text(json.dumps(self.export))
        with self.assertRaises(ValueError):
            builder.prepare('41', self.locations, self.out, allow_missing_media=True)

    def test_unavailable_mode_does_not_allow_paths_outside_the_export(self):
        self.movie['image'] = '../elsewhere.jpg'
        self.source.write_text(json.dumps(self.export))
        with self.assertRaises(ValueError):
            builder.prepare('41', self.locations, self.out, allow_missing_media=True)

    def test_reject_http_source_before_reading_token(self):
        with patch.dict('os.environ', {'YAPS_KINOPOISK_EXPORT_TOKEN': 'qa-test-value'}):
            with self.assertRaisesRegex(ValueError, 'HTTPS'):
                builder.read_source('http://example.test/data', 'kinopoisk')


if __name__ == '__main__':
    unittest.main()
