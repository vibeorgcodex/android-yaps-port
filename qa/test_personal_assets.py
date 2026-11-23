"""Offline acceptance checks for the assets staged into a personalized APK."""
import gzip
import hashlib
import io
import os
from pathlib import Path
import socket
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'scripts'))
import personal_assets as assets


class Response(io.BytesIO):
    def __init__(self, data=b'', status=200, **headers):
        super().__init__(data)
        self.status = status
        self.headers = headers
        self.length = int(headers['Content-Length']) if headers.get('Content-Length', '').isdigit() else None

    def getheader(self, key, default=None):
        return self.headers.get(key, default)

    def read(self, size=-1):
        block = super().read(size)
        if self.length is not None:
            self.length -= len(block)
        return block


class PersonalAssetsTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.base = Path(directory.name) / 'export'
        self.base.mkdir()
        self.store = assets.PersonalAssets(Path(directory.name) / 'staging')
        png = io.BytesIO()
        Image.new('RGB', (17, 13), 'purple').save(png, 'PNG')
        self.png = png.getvalue()
        self.url = 'https://cdn.example.org/фото?signature=PRIVATE-QUERY&expires=123#unused'

    def asset(self, data, extension):
        name = hashlib.sha256(data).hexdigest() + '.' + extension
        self.assertEqual((self.store.directory / name).read_bytes(), data)
        return 'asset:///personal/assets/' + name

    def test_streamed_utf8_and_content_deduplication(self):
        # The first block ends in the middle of a UTF-8 codepoint.
        data = b'x' + ('я' * (assets._CHUNK // 2 + 16)).encode()
        folder = self.base / 'Тексты'
        folder.mkdir()
        (folder / 'роман.txt').write_bytes(data)
        (self.base / 'same').symlink_to(folder / 'роман.txt')
        a = self.store.materialize('Тексты/роман.txt', 'text', self.base)
        b = self.store.materialize('same', 'text', self.base)
        c = self.store.materialize('Тексты\\роман.txt', 'text', self.base)
        self.assertEqual([a, b, c], [self.asset(data, 'txt')] * 3)
        self.assertEqual((self.store.count, self.store.bytes), (1, len(data)))
        self.assertEqual(len(list(self.store.directory.iterdir())), 1)

    def test_image_and_real_audio_video(self):
        (self.base / 'poster.bin').write_bytes(self.png)
        self.assertEqual(self.store.materialize('poster.bin', 'image', self.base), self.asset(self.png, 'png'))
        sample = ROOT / 'app/src/main/assets/media/open'
        for relative, kind, extension in [
            ('audio/outfoxing.m4a', 'audio', 'm4a'),
            ('videos/bunny.mp4', 'video', 'mp4'),
        ]:
            with self.subTest(kind=kind):
                result = self.store.materialize(relative, kind, sample)
                self.assertEqual(result, self.asset((sample / relative).read_bytes(), extension))
                with self.assertRaises(assets.AssetError):
                    self.store.materialize(relative, 'video' if kind == 'audio' else 'audio', sample)
        self.assertEqual(self.store.count, 3)

    def test_avif_baked_to_android26_image_preserves_dimensions_and_alpha(self):
        if 'AVIF' not in Image.registered_extensions().values():
            self.skipTest('Host Pillow has no AVIF encoder')
        for alpha, expected in [(180, 'png'), (255, 'jpg')]:
            with self.subTest(alpha=alpha):
                art = Image.new('RGBA', (32, 24), (20, 110, 205, alpha))
                art.save(self.base/'cover.avif',quality=95)
                uri = self.store.materialize('cover.avif','image',self.base)
                self.assertTrue(uri.endswith('.'+expected))
                p=self.store.directory / uri.rsplit('/',1)[1]
                self.assertEqual(p.stem,hashlib.sha256(p.read_bytes()).hexdigest())
                with Image.open(p) as real:
                    self.assertEqual(real.size,art.size)
                    r,g,b,a=real.convert('RGBA').getpixel((10,10))
                    self.assertEqual(a,alpha)
                    self.assertLess(max(abs(r-20),abs(g-110),abs(b-205)),8)

    def test_malformed_content_is_never_installed(self):
        cases = [
            ('image', self.png[:-24]), ('image', b'<html>login</html>'),
            ('audio', b'#EXTM3U\nhttps://cdn.example.org/play'), ('video', b'<!DOCTYPE html>'),
            ('text', b'x' * (assets._CHUNK - 2) + b'<html>private</html>'),
            ('text', b' \n\t'), ('text', b'hello\xff'), ('text', b'%PDF-1.2'),
        ]
        for kind, data in cases:
            with self.subTest(kind=kind, size=len(data)):
                (self.base / 'input').write_bytes(data)
                with self.assertRaises(assets.AssetError):
                    self.store.materialize('input', kind, self.base)
        self.assertEqual((self.store.count, list(self.store.directory.iterdir())), (0, []))

    def test_export_directory_boundary_and_forbidden_sources(self):
        outside = self.base.parent / 'private.txt'
        outside.write_text('outside')
        (self.base / 'outside').symlink_to(outside)
        (self.base / 'outside-dir').symlink_to(self.base.parent, target_is_directory=True)
        os.mkfifo(self.base / 'pipe')
        for ref in ('../private.txt', str(outside), 'outside', 'outside-dir/private.txt',
                    'pipe', 'file:///private', 'http://cdn.example.org/poster',
                    '//cdn.example.org/poster', 'C:\\cache\\cover', r'\\server\share\cover',
                    'https://person:PRIVATE-QUERY@cdn.example.org/media', 'https://127.0.0.1/key',
                    'https://[::ffff:127.0.0.1]/', 'https://239.0.0.2/', 'https://localhost/a',
                    'https://example.local/a', 'data:image/png;base64,ignored'):
            with self.subTest(ref=ref), patch.object(assets, '_open_https') as opener:
                with self.assertRaises(assets.AssetError) as error:
                    self.store.materialize(ref, 'image', self.base)
                self.assertNotIn('PRIVATE-QUERY', str(error.exception))
                opener.assert_not_called()
        with self.assertRaises(assets.AssetError):
            self.store.materialize('relative.png', 'image', None)
        self.assertFalse(list(self.store.directory.iterdir()))

    def test_signed_url_and_compressed_body(self):
        content = gzip.compress(self.png)
        response = Response(content, **{'Content-Type': 'image/png', 'Content-Encoding': 'gzip',
                                         'Content-Length': str(len(content))})
        with patch.object(assets, '_open_https', return_value=(Mock(), response)) as get:
            uri = self.store.materialize(self.url, 'image', None)
        get.assert_called_once_with('cdn.example.org', 443, '/%D1%84%D0%BE%D1%82%D0%BE?signature=PRIVATE-QUERY&expires=123')
        self.assertEqual(uri, self.asset(self.png, 'png'))
        self.assertEqual(self.store.bytes, len(self.png))
        self.assertNotIn('PRIVATE-QUERY', str(list(self.store.directory.iterdir())))

    def test_redirections_only_to_public_https(self):
        redirect = Response(status=302, Location='/moved?signature=PRIVATE-QUERY')
        with patch.object(assets, '_open_https', side_effect=[(Mock(), redirect), (Mock(), Response(self.png))]) as get:
            self.assertEqual(self.store.materialize(self.url, 'image', None), self.asset(self.png, 'png'))
        self.assertEqual(get.call_args.args, ('cdn.example.org', 443, '/moved?signature=PRIVATE-QUERY'))
        for address in ('http://cdn.example.org/image', 'https://[::1]/', 'https://person@cdn.example.org/'):
            with self.subTest(address=address):
                redirect = Response(status=307, Location=address)
                with patch.object(assets, '_open_https', return_value=(Mock(), redirect)) as opener:
                    with self.assertRaises(assets.AssetError):
                        self.store.materialize(self.url, 'image', None)
                    self.assertEqual(opener.call_count, 1)

    def test_private_dns_answer_rejected_before_connection(self):
        records = [(socket.AF_INET, socket.SOCK_STREAM, 0, '', (ip, 443)) for ip in ('8.8.8.8', '10.0.0.1')]
        with patch.object(assets, 'getproxies', return_value={}), patch.object(assets, 'proxy_bypass', return_value=False), \
                patch.object(assets.socket, 'getaddrinfo', return_value=records), patch.object(assets.socket, 'socket') as connect:
            with self.assertRaises(assets.AssetError):
                self.store.materialize(self.url, 'image', None)
            connect.assert_not_called()

    def test_status_type_length_and_byte_limit_errors_leave_no_staging_files(self):
        for response in (
            Response(self.png, 206), Response(self.png, 404), Response(status=302),
            Response(self.png, **{'Content-Range': 'bytes 0-12/99'}),
            Response(self.png, **{'Content-Type': 'text/html'}),
            Response(self.png, **{'Content-Type': 'image/jpeg'}),
            Response(self.png, **{'Content-Length': str(len(self.png) + 1)}),
            Response(self.png, **{'Content-Length': 'unknown'}),
            Response(b'<html>redirect</html>', **{'Content-Type': 'image/png'}),
            Response(gzip.compress(self.png)[:-2], **{'Content-Encoding': 'gzip'}),
        ):
            with self.subTest(headers=response.headers, status=response.status), \
                    patch.object(assets, '_open_https', return_value=(Mock(), response)):
                with self.assertRaises(assets.AssetError) as error:
                    self.store.materialize(self.url, 'image', None)
                self.assertNotIn('PRIVATE-QUERY', str(error.exception))
        limited = assets.PersonalAssets(self.store.root, max_bytes=len(self.png) - 1)
        for headers in ({}, {'Content-Length': str(len(self.png))}):
            with patch.object(assets, '_open_https', return_value=(Mock(), Response(self.png, **headers))):
                with self.assertRaisesRegex(assets.AssetError, 'limit'):
                    limited.materialize(self.url, 'image', None)
        self.assertEqual((limited.count, self.store.bytes, list(self.store.directory.iterdir())), (0, 0, []))


if __name__ == '__main__':
    unittest.main()
