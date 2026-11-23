"""Acceptance tests for the portable folder, independently of provider credentials."""
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import stat
import zipfile
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'scripts'))
from personal_snapshot import SnapshotError, create_bundle, import_snapshot, unpack_bundle, verify_snapshot


class PortableSnapshotTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.work = Path(tmp.name)
        self.portable = self.work / 'portable'
        self.root = self.portable / 'assets'
        self.files = self.root / 'personal/assets'
        self.files.mkdir(parents=True)
        self.catalog = self.root / 'personal/catalog.json'
        self.output = self.work / 'output'
        image = self.work / 'image.png'
        Image.new('RGBA', (21, 18), (20, 150, 40, 211)).save(image)
        self.image = self.add_asset(image.read_bytes(), 'png')
        self.text = self.add_asset('Текст.\n'.encode(), 'txt')
        self.book = {'type': 'book', 'id': 'b', 'title': 'Книга', 'image': self.image,
                     'textAsset': self.text, 'media': self.text}
        self.station = {'id': 's', 'type': 'station', 'title': 'Станция', 'artistImage': self.image,
                        'replyMeta': {'origin': 'QA'}, 'replyLink': 'О треке'}
        self.doc = {'schemaVersion': 1, 'ownerUid': '41', 'shelves': {
            'music': [], 'cinema': [], 'audiobooks': [], 'books': [{'title':'Читаю','items':[self.book, self.book]}]},
            'stations': [self.station], 'children': {'station:s': []}, 'musicWave': {
                'mainId': 's', 'contexts': {'s': {'item': self.station, 'shapeAsset': self.image,
                    'artworkAsset': self.image, 'image': self.image}}, 'eligibleByContext': {'s': ['s']}}}
        self.save()

    def add_asset(self, data, extension):
        filename = hashlib.sha256(data).hexdigest() + '.' + extension
        (self.files / filename).write_bytes(data)
        return 'asset:///personal/assets/' + filename

    def save(self):
        self.catalog.write_text(json.dumps(self.doc, ensure_ascii=False) + '\n')

    def no_published_folder(self):
        self.assertFalse(any(p.is_dir() for p in self.output.iterdir()))

    def test_both_layouts_and_repeated_immutable_import_without_network(self):
        expected_hash = hashlib.sha256(self.catalog.read_bytes()).hexdigest()
        with patch('socket.socket', side_effect=AssertionError('Network is forbidden')):
            folder, report = import_snapshot(self.portable, '41', self.output)
            # assemble stores APKs outside the dedicated, closed asset directory.
            (folder / 'ProtoPlus-Personal-qa.apk').touch()
            self.assertEqual((folder, report), import_snapshot(self.root, '41', self.output))
        self.assertEqual(folder, self.output / expected_hash)
        self.assertEqual(report['catalog_sha256'], expected_hash)
        self.assertEqual(report['asset_files'], 2)
        self.assertEqual(report['asset_bytes'], sum(p.stat().st_size for p in self.files.iterdir()))
        self.assertEqual(report['shelves']['books'], {'shelves':1,'items':2})
        self.assertEqual(verify_snapshot(folder / 'assets', '41'), report)
        self.assertEqual((folder / 'assets/personal/catalog.json').read_bytes(), self.catalog.read_bytes())
        for src in self.files.iterdir():
            self.assertEqual(src.read_bytes(), (folder / 'assets/personal/assets' / src.name).read_bytes())

    def test_key_types_owner_and_unknown_fields(self):
        for key, value in [('schemaVersion', True), ('schemaVersion', 2), ('ownerUid', '041'),
                           ('ownerUid', 41), ('httpArchive', {'cookies': ['test']})]:
            with self.subTest(key=key, value=value):
                bad = {**self.doc, key: value}
                self.catalog.write_text(json.dumps(bad))
                with self.assertRaises(ValueError):
                    import_snapshot(self.portable, '41', self.output)
        self.catalog.write_text('{"ownerUid":"41","ownerUid":"42"}')
        with self.assertRaisesRegex(ValueError, 'Duplicate'):
            import_snapshot(self.portable, '41', self.output)
        self.no_published_folder()

    def test_missing_extra_and_sensitive_files_forbidden_at_every_level(self):
        for extra in [self.portable/'session.har', self.root/'browser', self.files.parent/'cookies.json',
                      self.files/'other.txt', self.files / ('a'*64 + '.png')]:
            with self.subTest(level=extra.parent.name):
                extra.write_bytes(b'private')
                with self.assertRaises(SnapshotError):
                    import_snapshot(self.portable, '41', self.output)
                extra.unlink()
        (self.files / self.text.rsplit('/',1)[-1]).unlink()
        with self.assertRaisesRegex(SnapshotError, 'inventory'):
            import_snapshot(self.portable, '41', self.output)
        self.no_published_folder()

    def test_symlinks_in_source_and_destination_are_never_followed(self):
        for path in [self.files / self.image.rsplit('/',1)[-1], self.files, self.catalog, self.root, self.portable]:
            with self.subTest(component=path.name):
                moved = self.work / 'moved'
                path.rename(moved)
                path.symlink_to(moved, target_is_directory=moved.is_dir())
                with self.assertRaises(SnapshotError):
                    import_snapshot(self.portable, '41', self.output)
                path.unlink()
                moved.rename(path)
        self.no_published_folder()
        dest, _ = import_snapshot(self.root, '41', self.output)
        moved = self.work / 'original'
        dest.rename(moved)
        dest.symlink_to(moved, target_is_directory=True)
        with self.assertRaisesRegex(SnapshotError,'destination'):
            import_snapshot(self.portable, '41', self.output)

    def test_traversal_external_and_wrong_kind_link_in_every_reference_location(self):
        ctx = self.doc['musicWave']['contexts']['s']
        for obj, key, ref in [(self.book,'image','asset:///personal/assets/../other.png'),
                              (self.station,'artistImage','file:///tmp/hidden'),
                              (self.book,'media',self.image), (self.book,'textAsset','%2e%2e/book.txt'),
                              (ctx,'artworkAsset','https://cdn.example.org/q?token=PRIVATE'),
                              (ctx,'shapeAsset','asset:///personal/assets/'+'b'*64+'.svg'),
                              (self.station,'url','https://a.example.org/title?access_token=PRIVATE'),
                              (self.station,'url','https://127.0.0.1/a'),
                              (self.book,'title',self.image)]:
            with self.subTest(key=key):
                old = dict(obj)
                obj[key] = ref
                self.save()
                with self.assertRaises(ValueError) as exc:
                    import_snapshot(self.portable, '41', self.output)
                self.assertNotIn('PRIVATE', str(exc.exception))
                obj.clear()
                obj.update(old)
        self.no_published_folder()

    def test_container_cannot_carry_audio_and_music_cannot_carry_reader_text(self):
        for kind in ('station','album','playlist','artist','ott-showcase','ott-collection','ott-channel'):
            with self.subTest(kind=kind):
                self.doc['stations']=[{'type':kind,'id':'id','title':'Test','media':self.text}]
                self.save()
                with self.assertRaisesRegex(SnapshotError,'incompatible'):
                    verify_snapshot(self.root,'41')
        self.doc['stations']=[{'type':'track','id':'track','title':'Test','textAsset':self.text}]
        self.save()
        with self.assertRaisesRegex(SnapshotError,'printed book'):
            verify_snapshot(self.root,'41')

    def test_hash_and_kind_are_checked_even_for_correctly_named_files(self):
        png = self.files / self.image.rsplit('/',1)[1]
        png.write_bytes(b'not png')
        with self.assertRaisesRegex(ValueError, 'SHA-256'):
            import_snapshot(self.portable, '41', self.output)
        fake = self.add_asset(png.read_bytes(), 'png')
        png.unlink()
        raw = self.catalog.read_text().replace(self.image, fake)
        self.catalog.write_text(raw)
        with self.assertRaisesRegex(ValueError,'valid media'):
            import_snapshot(self.portable, '41', self.output)
        self.no_published_folder()

    def test_disguised_browser_archive_cannot_be_book_text(self):
        old = self.files / self.text.rsplit('/',1)[1]
        private = self.add_asset(b'{"log":{"version":"1.2","entries":[]}}','txt')
        self.catalog.write_text(self.catalog.read_text().replace(self.text,private))
        old.unlink()
        with self.assertRaisesRegex(ValueError, 'browser archive'):
            import_snapshot(self.root, '41', self.output)
        self.no_published_folder()

    def test_corrupt_and_augmented_existing_cache_never_silently_reused(self):
        folder, _ = import_snapshot(self.portable, '41', self.output)
        target = folder / 'assets/personal/assets' / self.image.rsplit('/',1)[1]
        original = target.read_bytes()
        target.write_bytes(b'bad')
        with self.assertRaisesRegex(ValueError, 'SHA-256'):
            import_snapshot(self.portable, '41', self.output)
        self.assertEqual(target.read_bytes(), b'bad')
        target.write_bytes(original)
        (target.parent / 'session.har').touch()
        with self.assertRaisesRegex(ValueError, 'inventory'):
            import_snapshot(self.portable, '41', self.output)
        self.assertFalse(any(self.output.glob('.snapshot-*')))

    def test_simultaneous_import_publishes_one_complete_snapshot(self):
        with ThreadPoolExecutor(max_workers=4) as pool:
            results = list(pool.map(lambda _: import_snapshot(self.portable, '41', self.output), range(4)))
        self.assertTrue(all(result == results[0] for result in results))
        self.assertEqual([p for p in self.output.iterdir() if p.is_dir()], [results[0][0]])

    def test_bundle_roundtrip_is_portable_reproducible_and_atomic(self):
        before, before_report = import_snapshot(self.portable, '41', self.output)
        archive = self.work / 'portable.zip'
        self.assertEqual(create_bundle(before / 'assets', archive, '41'), archive)
        original_zip = archive.read_bytes()
        self.assertEqual(create_bundle(self.root, archive, '41').read_bytes(), original_zip)
        with zipfile.ZipFile(archive) as z:
            self.assertEqual(z.namelist(), ['personal/catalog.json',
                *['personal/assets/'+p.name for p in sorted(self.files.iterdir())]])
        temporary = self.work / 'expand'
        with patch('socket.socket', side_effect=AssertionError('Network is forbidden')):
            clean = unpack_bundle(archive, temporary, '41')
            self.assertTrue(clean.is_relative_to(temporary))
            after_folder, after_report = import_snapshot(clean, '41', self.work / 'second-output')
        self.assertEqual(after_report, before_report)
        self.assertEqual(after_folder.name, before.name)
        self.book['textAsset'] = '../../private'
        self.save()
        with self.assertRaises(ValueError):
            create_bundle(self.root, archive, '41')
        self.assertEqual(archive.read_bytes(), original_zip)

    def test_member_names_types_inventory_and_limits_before_extract(self):
        archive = self.work / 'test.zip'
        temporary = self.work / 'unpack'
        def write_zip(extra=None, mode=stat.S_IFREG, include=True, prefix=''):
            with zipfile.ZipFile(archive, 'w') as out:
                for name, path in [('personal/catalog.json', self.catalog),
                                   *[('personal/assets/'+x.name,x) for x in self.files.iterdir() if include]]:
                    out.write(path, prefix + name)
                if extra is not None:
                    d = zipfile.ZipInfo(extra)
                    d.create_system = 3
                    d.external_attr = (mode | 0o600) << 16
                    out.writestr(d, 'other')
        for extra, mode, include in [
            ('../private', stat.S_IFREG, True), ('private.har',stat.S_IFREG,True),
            ('personal/assets/extra.png',stat.S_IFREG,True),
            ('personal/assets/'+'f'*64+'.png',stat.S_IFREG,True),
            ('personal/assets/'+'f'*64+'.png',stat.S_IFLNK,True),
            ('personal/assets/'+'f'*64+'.png', stat.S_IFIFO,True), (None,0,False),
        ]:
            with self.subTest(extra=extra,mode=mode):
                write_zip(extra,mode,include)
                with self.assertRaises(ValueError):
                    unpack_bundle(archive, temporary, '41')
                self.assertFalse(list(temporary.iterdir()))
        write_zip(prefix='assets/')
        root = unpack_bundle(archive, temporary, '41')
        self.assertTrue((root / 'personal/catalog.json').is_file())
        with self.assertRaisesRegex(ValueError,'owner'):
            unpack_bundle(archive, temporary, '42')
        for threshold in ('_MAX_BUNDLE','_MAX_MEMBER','_MAX_CATALOG','_MAX_ENTRIES','_MAX_CENTRAL'):
            with self.subTest(threshold=threshold), patch('personal_snapshot.'+threshold, 1):
                with self.assertRaises(ValueError):
                    unpack_bundle(archive, temporary, '41')
        self.assertEqual(list(temporary.iterdir()), [root])
        self.assertFalse((self.work/'private').exists())

    def test_availability_ott_and_media_hash_contract(self):
        from kinopoisk_ott import ott_identity
        links = ['https://hd.kinopoisk.ru/film/'+'a'*32, 'https://hd.kinopoisk.ru/showcase/pack',
                 'https://hd.kinopoisk.ru/channels?openedChannelId='+'1'*32]
        items = [{'type':'ott-collection','id':'ott-collection-'+'a'*24,'title':'Подборка'}]
        for link in links:
            kind, ident = ott_identity(link)
            items.append({'type':kind,'id':ident,'title':'Название','url':link})
        self.doc['shelves']['cinema'] = [{'title':'OTT','items':items}]
        self.doc['availability'] = {'missingMedia': {'kinopoisk': {'image':247}, 'bookmate':{'text':3}}}
        self.book['mediaSha256'] = self.text.rsplit('/',1)[1].partition('.')[0]
        self.save()
        self.assertEqual(verify_snapshot(self.root,'41')['shelves']['cinema']['items'],4)
        for key, value in [('music',{'token':2}), ('unknown',{'image':1}), ('music',{'audio':False}), ('music',{'text':0})]:
            bad = {**self.doc, 'availability':{'missingMedia':{key:value}}}
            self.catalog.write_text(json.dumps(bad))
            with self.assertRaises(ValueError):
                verify_snapshot(self.root,'41')
        self.book['mediaSha256']='0'*64
        self.save()
        with self.assertRaisesRegex(ValueError,'SHA-256'):
            verify_snapshot(self.root,'41')
        self.book.pop('mediaSha256')
        items[1]['id']='hd-'+'b'*32
        self.save()
        with self.assertRaisesRegex(ValueError, 'OTT'):
            verify_snapshot(self.root,'41')


if __name__ == '__main__':
    unittest.main()
