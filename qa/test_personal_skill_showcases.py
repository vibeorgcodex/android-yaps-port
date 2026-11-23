"""The distributed skill launcher, a clean tagged checkout and a synthetic anonymous export."""
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from zipfile import ZipFile

from PIL import Image
from personal_showcase_fixture import create

ROOT = Path(__file__).resolve().parents[1]


class SkillShowcases(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory()
        base = Path(cls.temp.name)
        with ZipFile(ROOT / 'distribution/personal-android-build-skill.zip') as bundle:
            bundle.extractall(base / 'installed')
        cls.launcher = base / 'installed/personal-android-build/scripts/run.py'
        spec = importlib.util.spec_from_file_location('released_showcases', cls.launcher)
        skill = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(skill)
        cls.checkout = base / 'checkout'
        cls.checkout.mkdir()
        shutil.copytree(ROOT / 'scripts', cls.checkout / 'scripts', ignore=shutil.ignore_patterns('__pycache__'))
        def git(*args):
            subprocess.run(['git', '-C', cls.checkout, *args], check=True, capture_output=True)
        git('init', '-q')
        git('add', 'scripts')
        git('-c', 'user.name=Test', '-c', 'user.email=test@example.invalid',
            '-c', 'commit.gpgsign=false', 'commit', '-qm', 'Synthetic offline release')
        git('tag', skill.RELEASE)
        cls.guard = base / 'python'
        cls.guard.mkdir()
        (cls.guard / 'sitecustomize.py').write_text(
            "import os, socket\n"
            "def blocked(*args, **kwargs):\n"
            "    with open(os.environ['SHOWCASE_NET_LOG'], 'a') as f: f.write('attempt\\n')\n"
            "    raise OSError('test environment offline')\n"
            "socket.getaddrinfo = socket.create_connection = blocked\n")

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.base = Path(temp.name)
        self.har = self.base / 'anonymous.har'
        self.out = self.base / 'owner'
        self.net = self.base / 'attempts'
        create(self.har)

    def launch(self, *extras):
        env = {**os.environ, 'PYTHONPATH': str(self.guard), 'SHOWCASE_NET_LOG': str(self.net)}
        return subprocess.run([sys.executable, self.launcher, 'showcases', '--checkout', self.checkout,
                               '--output', self.out, *extras], text=True, capture_output=True, env=env)

    def report(self):
        return json.loads((self.out / 'coverage.json').read_bytes())

    def test_anonymous_har_uses_exact_art_and_two_separate_public_shelves_without_network(self):
        result = self.launch('--har', self.har)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertFalse(self.net.exists())
        summary = json.loads(result.stdout)
        self.assertEqual(summary['snapshot'], str(self.out / 'public_books'))
        report = self.report()
        self.assertTrue(report['complete'])
        self.assertEqual(report['snapshot'], {'shelves': 2, 'items': 2, 'coversDownloaded': 2, 'coversRemoteOnly': 0,
                                             'editionsWithoutCover': 0, 'written': True})
        folder = self.out / 'public_books'
        model = json.loads((folder / 'catalog.json').read_bytes())
        self.assertEqual([i['type'] for i in model['items']], ['book', 'audiobook'])
        self.assertEqual([s['title'] for s in model['shelves']], ['Печатная витрина', 'Звуковая витрина'])
        for item in model['items']:
            image = folder / item['image'].removeprefix('asset:///public_books/')
            self.assertEqual(image.stem, hashlib.sha256(image.read_bytes()).hexdigest())

    def test_plain_svg_har_image_is_rasterized_into_an_android_cover(self):
        doc = json.loads(self.har.read_bytes())
        picture = next(e for e in doc['log']['entries'] if e['response']['content']['mimeType'] == 'image/png')
        picture['response']['content'] = {'mimeType': 'image/svg+xml',
            'text': '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 72 72"><circle cx="36" cy="36" r="24" fill="#9274bc"/></svg>'}
        self.har.write_text(json.dumps(doc))
        result = self.launch('--har', self.har)
        self.assertEqual(result.returncode, 0, result.stderr or result.stdout)
        self.assertFalse(self.net.exists())
        catalog = json.loads((self.out / 'public_books/catalog.json').read_bytes())
        image = catalog['items'][0]['image'].removeprefix('asset:///public_books/')
        with Image.open(self.out / 'public_books' / image) as cover:
            self.assertIn(cover.format, ('PNG', 'WEBP'))
            self.assertEqual(cover.width, cover.height)
            pixels = cover.convert('RGBA')
            self.assertEqual(pixels.getpixel((0, 0))[3], 0)
            self.assertEqual(pixels.getpixel((cover.width // 2, cover.height // 2)), (146, 116, 188, 255))

    def test_partial_har_an_authenticated_image_response_is_never_used(self):
        doc = json.loads(self.har.read_bytes())
        picture = next(e for e in doc['log']['entries'] if e['response']['content']['mimeType'] == 'image/png')
        picture['request']['headers'] = [{'name': 'Cookie', 'value': 'session=example-private-marker'}]
        self.har.write_text(json.dumps(doc))
        result = self.launch('--har', self.har)
        self.assertEqual(result.returncode, 2, result.stderr)
        self.assertFalse(self.net.exists())
        report = self.report()
        self.assertTrue(report['collectionComplete'])
        self.assertFalse(report['complete'])
        self.assertEqual(report['snapshot']['coversDownloaded'], 1)
        self.assertEqual(report['snapshot']['coversRemoteOnly'], 1)
        for file in self.out.rglob('*.json'):
            self.assertNotIn(b'example-private-marker', file.read_bytes())

    def test_blocked_live_and_empty_offline_preserve_the_prior_catalog_and_report_no_new_snapshot(self):
        self.assertEqual(self.launch('--har', self.har).returncode, 0)
        catalog = self.out / 'public_books/catalog.json'
        old = catalog.read_bytes()
        self.har.write_text(json.dumps({'log': {'entries': []}}))
        for arguments in (('--har', self.har), ()):
            with self.subTest(arguments=arguments):
                result = self.launch(*arguments)
                self.assertEqual(result.returncode, 2, result.stderr)
                self.assertIsNone(json.loads(result.stdout)['snapshot'])
                self.assertEqual(self.report()['snapshot'], {'written': False, 'previousRetained': True})
                self.assertFalse(self.report()['complete'])
                self.assertEqual(catalog.read_bytes(), old)
        self.assertTrue(self.net.exists())

    def test_invalid_har_reports_failure_without_creating_a_catalog(self):
        self.har.write_text('{invalid json')
        result = self.launch('--har', self.har)
        self.assertEqual(result.returncode, 1)
        self.assertEqual(self.report()['complete'], False)
        self.assertFalse((self.out / 'public_books/catalog.json').exists())
        self.assertFalse(self.net.exists())


if __name__ == '__main__':
    unittest.main()
