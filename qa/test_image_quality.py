"""Sensitivity checks for the APK artwork comparison using independent altered assets."""
import importlib.util
import io
from pathlib import Path
import struct
import unittest

from PIL import Image, ImageDraw, ImageFilter
from PIL.PngImagePlugin import PngInfo


def png(image):
    data = io.BytesIO()
    image.save(data, format='PNG')
    return data.getvalue()


path = Path(__file__).with_name('check-image-quality.py')
spec = importlib.util.spec_from_file_location('image_quality', path)
quality = importlib.util.module_from_spec(spec)
spec.loader.exec_module(quality)


class ArtworkSensitivity(unittest.TestCase):
    def setUp(self):
        self.art = Image.new('RGBA', (128, 96), (34, 80, 210, 0))
        draw = ImageDraw.Draw(self.art)
        draw.ellipse((14, 8, 110, 88), fill=(170, 120, 30, 210))
        for x in range(32, 90, 4):
            draw.line((x, 28, x, 68), fill=(255, 255, 255, 255), width=2)
        self.original = png(self.art)

    def compare(self, changed):
        data = png(changed)
        return quality.compare('sample.png', self.original, data, data == self.original)

    def test_identical_and_reencoded_lossless_render_equally(self):
        rgba = self.compare(self.art)
        self.assertTrue(rgba['rgbaIdentical'])
        self.assertEqual(rgba['errors'], [])
        converted = io.BytesIO()
        self.art.save(converted, format='WEBP', lossless=True, exact=True)
        row = quality.compare('sample.png', self.original, converted.getvalue(), False)
        self.assertEqual(row['ssim'], 1)
        self.assertTrue(row['rgbaIdentical'])

    def test_alpha_fill_is_detected(self):
        flat = self.art.copy()
        flat.putalpha(255)
        row = self.compare(flat)
        self.assertIn('alpha', row['errors'])
        self.assertEqual(row['alphaMax'], 255)

    def test_blurred_glyph_fails_edges_and_structure(self):
        blur = self.art.convert('RGB').filter(ImageFilter.GaussianBlur(3))
        blur.putalpha(self.art.getchannel('A'))
        row = self.compare(blur)
        self.assertEqual(row['alphaMax'], 0)
        self.assertIn('luma SSIM', row['errors'])
        self.assertIn('edge p95', row['errors'])

    def test_wrong_dimensions_fail(self):
        self.assertIn('upright dimensions changed', self.compare(self.art.resize((96, 128)))['errors'])

    def test_same_bytes_of_pixels_but_different_tone_curve_fail(self):
        linear = PngInfo()
        linear.add(b'gAMA', struct.pack('>I', 100000))
        memory = io.BytesIO()
        self.art.save(memory, format='PNG', pnginfo=linear)
        row = quality.compare('sample.png', memory.getvalue(), self.original, False)
        self.assertTrue(row['rgbaIdentical'])
        self.assertIn('gamma changed', row['errors'])


if __name__ == '__main__':
    unittest.main()
