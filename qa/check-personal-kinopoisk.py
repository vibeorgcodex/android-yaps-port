#!/usr/bin/env python3
"""Offline contract tests; all owners and shelf data are generated for this run."""
import base64
import json
import os
import secrets
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'scripts'))
import personal_kinopoisk as kp


class PersonalCinema(unittest.TestCase):
    def setUp(self):
        self.uid = str((1 << 46) + secrets.randbits(46))
        self.other = str(int(self.uid) + 1)
        self.film = {'film_id': 21, 'type': 'FILM', 'nameRu': 'Название А', 'year': 2000,
                     'posterUrl': 'https://art.example/cover.jpg', 'privateDebug': 'private-value'}
        self.series = {'id': 'kp-32', 'url': 'https://www.kinopoisk.ru/series/32/', 'title': 'Название Б'}
        self.shelves = [{'id': 'first', 'title': 'Полка Б', 'items': [self.series, self.film, self.series]},
                        {'id': 'empty', 'title': 'Полка А', 'items': []},
                        {'id': 'again', 'title': 'Полка Б', 'items': [self.film]}]
        self.payload = {'ownerUid': int(self.uid), 'shelves': self.shelves, 'session': 'private-value'}

    def test_rank_shelves_repeats_ids_and_metadata(self):
        data = kp.normalize(self.payload, self.uid)
        self.assertEqual(list(data), ['cinema'])
        rows = data['cinema']
        self.assertEqual([(r['id'], r['title']) for r in rows], [(s['id'], s['title']) for s in self.shelves])
        self.assertEqual([[i['id'] for i in r['items']] for r in rows], [['kp-32', 'kp-21', 'kp-32'], [], ['kp-21']])
        self.assertEqual(rows[0]['items'][0]['type'], 'series')
        self.assertEqual(rows[0]['items'][1], {'id': 'kp-21', 'title': 'Название А', 'type': 'movie',
                         'url': 'https://www.kinopoisk.ru/film/21/', 'subtitle': '2000',
                         'image': self.film['posterUrl']})
        self.assertNotIn(self.uid, json.dumps(data))
        self.assertNotIn('private-value', json.dumps(data))

    def test_owner_declaration_and_consistency(self):
        for invalid in [{'shelves': []}, {'uid': self.uid, 'shelves': []}, {'ownerUid': self.other, 'shelves': []},
                        {'ownerUid': self.uid, 'uid': self.other, 'shelves': []},
                        {'ownerUid': self.uid, 'shelves': [{'ownerUid': self.other, 'title': 'X', 'items': []}]},
                        {'ownerUid': self.uid, 'shelves': [{'title': 'X', 'items': [dict(self.film, ownerUid=self.other)]}]}]:
            with self.subTest(), self.assertRaises(ValueError):
                kp.normalize(invalid, self.uid)
        with self.assertRaises(ValueError):
            kp.normalize({'ownerUid': True, 'shelves': []}, True)
        self.assertEqual(kp.normalize({'ownerUid': self.uid, 'cinema': []}, self.uid), {'cinema': []})

    def test_atomic_validation_does_not_drop_bad_titles_or_shelves(self):
        bad = [dict(self.film, kinopoiskId=22), dict(self.film, type='unknown'),
               dict(self.film, isSeries=True), dict(self.series, url='https://www.kinopoisk.ru/series/12/'),
               dict(self.series, url='https://www.kinopoisk.ru/film/32/', type='series'),
               {'id': True, 'title': 'X', 'type': 'movie'}]
        for tile in bad:
            with self.subTest(), self.assertRaises(ValueError):
                kp.normalize({'ownerUid': self.uid, 'shelves': [self.shelves[0], {'title': 'X', 'items': [tile]}]}, self.uid)
        with self.assertRaises(ValueError):
            kp.normalize(dict(self.payload, cinema=[]), self.uid)

    def test_only_public_asset_links_are_packaged(self):
        for url in ['file:///account.json', 'https://name:secret@example.org/img',
                    'https://example.org/private?oauth_token=private-value', 'https://example.org/image#sessionid=x',
                    'https://example.org:bad/art']:
            with self.subTest(), self.assertRaises(ValueError) as error:
                kp.normalize({'ownerUid': self.uid, 'cinema': [{'title': 'X', 'items': [dict(self.film, media=url)]}]}, self.uid)
            self.assertNotIn('private-value', str(error.exception))

    def test_downloaded_files_stay_in_export_and_match_media_role(self):
        image = base64.b64decode('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jqLcAAAAASUVORK5CYII=')
        with tempfile.TemporaryDirectory() as tmp:
            parent = Path(tmp)
            base = parent / 'export'
            base.mkdir()
            (base / 'images').mkdir()
            (base / 'images/poster.png').write_bytes(image)
            (base / 'teaser.mp4').write_bytes(bytes.fromhex('000000186674797069736f6d0000000069736f6d6d703432'))
            (parent / 'outside.png').write_bytes(image)
            (base / 'external-link.png').symlink_to(parent / 'outside.png')
            (base / 'broken.png').write_bytes(b'')
            tile = dict(self.film, image='images/poster.png', media='teaser.mp4', cinemaLogo='images/poster.png',
                        cinemaBackdrop='images/poster.png')
            def doc(tile):
                return {'ownerUid': self.uid, 'shelves': [{'title': 'X', 'items': [tile]}]}
            file = base / 'profile.json'
            file.write_text(json.dumps(doc(tile)))
            imported = kp.load_kinopoisk_export(file, self.uid)['cinema'][0]['items'][0]
            for key in ('image', 'media', 'cinemaLogo', 'cinemaBackdrop'):
                self.assertEqual(imported[key], tile[key])
            for key, value in [('image', '../outside.png'), ('image', str(parent / 'outside.png')),
                               ('image', 'external-link.png'), ('image', 'broken.png'), ('image', 'absent.jpg'),
                               ('image', 'teaser.mp4'), ('media', 'images/poster.png')]:
                with self.subTest(), self.assertRaises(ValueError):
                    kp.normalize(doc(dict(tile, **{key: value})), self.uid, asset_root=base)

    def test_packager_can_defer_missing_media_but_cannot_escape_export(self):
        with tempfile.TemporaryDirectory() as directory:
            parent = Path(directory)
            base = parent / 'export'
            base.mkdir()
            (base / 'outside').symlink_to(parent, target_is_directory=True)
            key = 'a' * 32
            ott = {'id': 'hd-' + key, 'type': 'ott-title', 'title': 'X', 'url': 'https://hd.kinopoisk.ru/film/' + key}
            for tile in (self.film, ott):
                media = {k: 'local/' + k for k in ('media','cinemaBackdrop','cinemaLogo','image')}
                doc = {'ownerUid': self.uid, 'cinema': [{'title': 'x', 'items': [dict(tile, **media)]}]}
                with self.assertRaises(ValueError):
                    kp.normalize(doc, self.uid, asset_root=base)
                result = kp.normalize(doc, self.uid, asset_root=base, defer_media_validation=True)['cinema'][0]['items'][0]
                self.assertEqual(media, {k:result[k] for k in media})
                for invalid in ('../x', 'outside/not-created', '%6futside/not-created', '%2Fetc'):
                    doc['cinema'][0]['items'][0]['media'] = invalid
                    with self.subTest(), self.assertRaises(ValueError):
                        kp.normalize(doc, self.uid, asset_root=base, defer_media_validation=True)

    def test_signed_media_requires_explicit_in_memory_mode_and_safe_permalink(self):
        signed = 'https://art.example/clip.mp4?Expires=12345&Signature=private-value'
        tile = dict(self.film, media=signed, url='https://www.kinopoisk.ru/film/21/?utm_source=example')
        doc = {'ownerUid': self.uid, 'shelves': [{'title': 'X', 'items': [tile]}]}
        with self.assertRaises(ValueError):
            kp.normalize(doc, self.uid)
        imported = kp.normalize(doc, self.uid, allow_temporary_media=True)['cinema'][0]['items'][0]
        self.assertEqual(imported['media'], signed)
        self.assertEqual(imported['url'], 'https://www.kinopoisk.ru/film/21/')
        for key, invalid in [('url', signed), ('media', 'https://art.example/clip.mp4?oauth_token=private-value')]:
            tile[key] = invalid
            with self.subTest(), self.assertRaises(ValueError) as error:
                kp.normalize(doc, self.uid, allow_temporary_media=True)
            self.assertNotIn('private-value', str(error.exception))
            tile[key] = imported.get(key)

    def test_cli_has_private_output_and_count_only_logs(self):
        with tempfile.TemporaryDirectory() as d:
            source, target = Path(d) / 'source.json', Path(d) / 'out.json'
            source.write_text(json.dumps(self.payload), encoding='utf-8')
            args = [sys.executable, str(ROOT / 'scripts/personal_kinopoisk.py'), '--input', str(source), '--output', str(target)]
            proc = subprocess.run(args, capture_output=True, text=True, env={**os.environ, 'YAPS_PERSONAL_UID': self.uid})
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertEqual(proc.stdout.strip(), '3 shelves, 4 entries')
            self.assertEqual(target.stat().st_mode & 0o777, 0o600)
            previous = target.read_bytes()
            source.write_text('{"ownerUid":' + self.uid + ',"ownerUid":' + self.uid + ',"shelves":[]}')
            proc = subprocess.run(args, capture_output=True, text=True, env={**os.environ, 'YAPS_PERSONAL_UID': self.uid})
            self.assertEqual(proc.returncode, 2)
            self.assertNotIn(self.uid, proc.stdout + proc.stderr)
            self.assertEqual(previous, target.read_bytes())
        with self.assertRaises(ValueError):
            kp.write_private(ROOT / 'qa/personal-export-would-be-visible.json', {})


if __name__ == '__main__':
    unittest.main()
