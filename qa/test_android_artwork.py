"""Decoded fidelity, source identity and unchanged legacy/animated Android artwork."""
import hashlib
import math
from pathlib import Path
import random
import struct
import sys
import tempfile
import unittest

from PIL import Image, ImageChops, ImageCms, ImageDraw, ImageOps, PngImagePlugin

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'scripts'))
from android_artwork import MIN_SSIM, optimize_image
from personal_assets import AssetError, PersonalAssets


def synthetic_photo():
    rng = random.Random(7)
    image = Image.new('RGB', (384, 256))
    data = []
    for y in range(image.height):
        for x in range(image.width):
            value = int(100 + 27 * math.sin(y / 9 + x / 31) + 24 * math.cos(x / 28) + rng.uniform(-17, 17))
            data.append((value + int(25 * math.sin(y / 37)) + 12, value + 7, value - int(28 * math.cos(x / 70))))
    image.putdata(data)
    return image


def lettering():
    image = Image.new('RGBA', (384, 160), (52, 173, 219, 0))
    draw = ImageDraw.Draw(image)
    for x in range(5, 375, 7):
        draw.line((x, 14, x + 14, 131), fill=(x % 255, 69, 190, (x * 3) % 255), width=2)
    draw.text((14, 136), 'Screen 7 / A', fill=(253, 235, 121, 255))
    return image


class AndroidArtwork(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.base = Path(tmp.name)
        self.source = self.base / 'source'
        self.output = self.base / 'result'

    def test_photo_preserves_dimensions_and_outperforms_original_without_recompression(self):
        synthetic_photo().save(self.source, format='JPEG', quality=99, subsampling=0)
        result = optimize_image(self.source, self.output)
        self.assertEqual(result.encoding, 'lossy-webp')
        self.assertGreaterEqual(result.ssim, MIN_SSIM)
        self.assertLess(result.output_bytes, result.source_bytes * 0.8)
        self.assertEqual(result.output_bytes, self.output.stat().st_size)
        with Image.open(self.source) as a, Image.open(self.output) as b:
            self.assertEqual((b.size, b.format), (a.size, 'WEBP'))
            diff = ImageChops.difference(a.convert('RGB'), b.convert('RGB')).histogram()
            mse = sum((i % 256) ** 2 * n for i, n in enumerate(diff)) / (3 * a.width * a.height)
            self.assertGreater(10 * math.log10(255 ** 2 / mse), 41)
        again = self.base / 'again'
        self.assertFalse(optimize_image(self.output, again).optimized)
        self.assertEqual(self.output.read_bytes(), again.read_bytes())

    def test_opaque_rgba_camera_can_use_guarded_photo_path(self):
        original = synthetic_photo().convert('RGBA')
        original.save(self.source, format='PNG')
        result = optimize_image(self.source, self.output)
        self.assertEqual(result.encoding, 'lossy-webp')
        with Image.open(self.output) as b:
            self.assertEqual(b.convert('RGBA').getchannel('A').getextrema(), (255,255))

    def test_alpha_and_sharp_lettering_are_pixel_exact_including_hidden_rgb(self):
        original = lettering()
        original.save(self.source, format='PNG', compress_level=0)
        result = optimize_image(self.source, self.output)
        self.assertEqual(result.encoding, 'lossless-webp')
        self.assertEqual(result.alpha_max_error, 0)
        with Image.open(self.output) as decoded:
            self.assertEqual(decoded.convert('RGBA').tobytes(), original.tobytes())

    def test_exif_and_icc_have_the_same_display_orientation_and_color_profile(self):
        original = synthetic_photo()
        icc = ImageCms.ImageCmsProfile(ImageCms.createProfile('sRGB')).tobytes()
        exif = Image.Exif()
        exif[274] = 6
        original.save(self.source, format='JPEG', quality=99, subsampling=0, icc_profile=icc, exif=exif)
        result = optimize_image(self.source, self.output)
        self.assertTrue(result.optimized)
        with Image.open(self.source) as a, Image.open(self.output) as b:
            self.assertEqual(b.size, ImageOps.exif_transpose(a).size)
            self.assertEqual(b.info['icc_profile'], icc)
            self.assertIn(b.getexif().get(274), (None, 1))

    def test_non_srgb_png_gamma_or_primaries_without_icc_keeps_source(self):
        for chunk, value in [(b'gAMA', struct.pack('!I', 100000)),
                             (b'cHRM', struct.pack('!8I', 31270,32900,68000,32000,26500,69000,15000,6000))]:
            with self.subTest(chunk=chunk):
                meta = PngImagePlugin.PngInfo()
                meta.add(chunk, value)
                synthetic_photo().save(self.source, format='PNG', pnginfo=meta)
                with Image.open(self.source) as source:
                    self.assertIn('gamma' if chunk==b'gAMA' else 'chromaticity', source.info)
                result = optimize_image(self.source, self.output)
                self.assertEqual((result.encoding,result.ext), ('original','png'))
                self.assertEqual(self.source.read_bytes(), self.output.read_bytes())

    def test_animations_alpha_frames_and_delays_are_original_bytes(self):
        a = lettering()
        b = a.transpose(Image.Transpose.FLIP_LEFT_RIGHT)
        for kind in ('GIF', 'PNG', 'WEBP'):
            with self.subTest(kind=kind):
                a.save(self.source, format=kind, save_all=True, append_images=[b], duration=[80, 160], loop=3)
                result = optimize_image(self.source, self.output)
                self.assertFalse(result.optimized)
                self.assertEqual(self.source.read_bytes(), self.output.read_bytes())
                with Image.open(self.output) as image:
                    self.assertEqual(image.n_frames, 2)

    def test_small_and_high_bit_depth_originals_keep_their_container(self):
        for original in (Image.new('RGB',(8,9),'green'), Image.new('I;16',(128,88),39001)):
            original.save(self.source, format='PNG',compress_level=0)
            result = optimize_image(self.source, self.output)
            self.assertFalse(result.optimized)
            self.assertEqual(self.output.read_bytes(), self.source.read_bytes())

    def test_checks_raw_hash_even_after_dedup_and_names_output_by_new_digest(self):
        lettering().save(self.source, format='PNG', compress_level=0)
        raw = self.source.read_bytes()
        raw_hash = hashlib.sha256(raw).hexdigest()
        store = PersonalAssets(self.base / 'stage')
        uri = store.materialize('source','image',self.base,expected_sha256=raw_hash)
        out = store.directory / uri.rsplit('/',1)[1]
        self.assertEqual(out.stem, hashlib.sha256(out.read_bytes()).hexdigest())
        self.assertNotEqual(raw_hash, out.stem)
        self.assertEqual(uri, store.materialize('source','image',self.base))
        with self.assertRaisesRegex(AssetError,'hash mismatch'):
            store.materialize('source','image',self.base,expected_sha256=out.stem)
        self.assertEqual(store.artwork_report, {'unique_inputs':1,'optimized':1,
                    'source_bytes':len(raw),'encoder_input_bytes':len(raw),'encoder_output_bytes':out.stat().st_size})


if __name__ == '__main__':
    unittest.main()
