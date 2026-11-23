"""Static local SVG import, alpha/gradient fidelity, and an optional original-kit comparison."""
import hashlib
import io
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'scripts'))
from personal_assets import AssetError, PersonalAssets
from personal_shape import _parse


class PersonalShapeTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.base = Path(directory.name)
        self.store = PersonalAssets(self.base / 'output')

    def test_transparent_mask_gradient_and_identical_output_uri(self):
        svg = self.base / 'shape.svg'
        svg.write_text("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 50">
          <defs><linearGradient id="shade"><stop stop-color="red"/>
            <stop offset="1" stop-color="blue"/></linearGradient>
            <mask id="oval"><ellipse cx="50" cy="25" rx="45" ry="20" fill="white"/></mask></defs>
          <rect width="100" height="50" fill="url(#shade)" mask="url(#oval)"/></svg>""")
        uri = self.store.materialize(svg.name, 'image', self.base)
        output = self.store.directory / uri.rsplit('/', 1)[1]
        self.assertEqual(uri, 'asset:///personal/assets/' + hashlib.sha256(output.read_bytes()).hexdigest() + output.suffix)
        self.assertIn(output.suffix, ('.png', '.webp'))
        with Image.open(output) as image:
            self.assertEqual((image.mode, image.size), ('RGBA', (640, 320)))
            self.assertEqual(image.getpixel((2, 2))[3], 0)
            self.assertEqual(image.getpixel((320, 160))[3], 255)
            left, right = image.getpixel((100, 160)), image.getpixel((540, 160))
            self.assertGreater(left[0], right[0] + 100)
            self.assertGreater(right[2], left[2] + 100)
        with patch('personal_assets.rasterize_shape') as rerender:
            self.assertEqual(uri, self.store.materialize(svg.name, 'shape', self.base))
            rerender.assert_not_called()
        self.assertEqual((self.store.count, self.store.bytes), (1, output.stat().st_size))

    def test_refuses_documents_external_resources_and_scripts_before_render(self):
        ns = 'xmlns="http://www.w3.org/2000/svg"'
        cases = [
            '<script>alert(1)</script>', '<image href="file:///etc/passwd"/>',
            '<rect onclick="run()"/>', '<style>@import url(https://cdn.example.org/foo);</style>',
            '<rect style="fill:url(https://cdn.example.org/foo)"/>', '<g xml:base="file:///tmp"/>',
            '<foreignObject/>', '<rect fill="url(#absent)"/>',
            '<defs><linearGradient href="https://cdn.example.org/gradient"/></defs>',
            '<rect style="fill:u\\72l(file:///tmp/x)"/>',
        ]
        documents = [f'<svg {ns} width="64" height="64">{body}</svg>' for body in cases]
        documents.extend([f'<!DOCTYPE svg SYSTEM "file:///tmp/file"><svg {ns}/>',
                          f'<?xml-stylesheet href="file:///tmp/foo"?><svg {ns}/>'])
        with patch('personal_shape.subprocess.run') as renderer:
            for doc in documents:
                with self.subTest(doc=doc):
                    (self.base / 'input.svg').write_text(doc)
                    with self.assertRaises(AssetError):
                        self.store.materialize('input.svg', 'shape', self.base)
            renderer.assert_not_called()
        self.assertEqual(list(self.store.directory.iterdir()), [])

    @unittest.skipUnless(os.environ.get('PERSONAL_SHAPE_KIT_DIR') and shutil.which('inkscape'),
                         'Set PERSONAL_SHAPE_KIT_DIR to compare the actual provided kit with Inkscape')
    def test_original_kit_against_independent_renderer(self):
        import numpy as np

        directory = Path(os.environ['PERSONAL_SHAPE_KIT_DIR'])
        files = sorted(directory.glob('*.svg'))
        self.assertGreaterEqual(len(files), 3)
        for file in files:
            _parse(file.read_bytes())
        for name in ('rock-glacier.svg', 'punk-coral.svg', 'metal-turquoise.svg'):
            with self.subTest(name=name):
                src = (directory / name).read_bytes()
                uri = self.store.materialize(name, 'shape', directory)
                with Image.open(self.store.directory / uri.rsplit('/', 1)[1]) as image:
                    actual = np.asarray(image.convert('RGBA')).astype(float)
                rendered = subprocess.run(
                    ['inkscape', '--pipe', '--export-type=png', '--export-width=640', '--export-filename=-'],
                    input=src, stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True, timeout=120,
                    env={**os.environ, 'INKSCAPE_PROFILE_DIR': str(self.base), 'OMP_NUM_THREADS': '1'})
                with Image.open(io.BytesIO(rendered.stdout)) as image:
                    reference = np.asarray(image.convert('RGBA')).astype(float)
                actual_mask, reference_mask = actual[:, :, 3] >= 128, reference[:, :, 3] >= 128
                intersection = actual_mask & reference_mask
                mask_iou = intersection.sum() / (actual_mask | reference_mask).sum()
                rgb_mae = np.abs(actual[:, :, :3] - reference[:, :, :3])[intersection].mean()
                actual_color = np.median(actual[:, :, :3][intersection], axis=0)
                expected_color = np.median(reference[:, :, :3][intersection], axis=0)
                import colorsys
                hue_delta = abs(colorsys.rgb_to_hsv(*(actual_color / 255))[0]
                                - colorsys.rgb_to_hsv(*(expected_color / 255))[0])
                hue_degrees = min(hue_delta, 1 - hue_delta) * 360
                print(f'{name}: alpha IoU={mask_iou:.6f}, RGB MAE={rgb_mae:.3f}/255, hue Δ={hue_degrees:.2f}°')
                self.assertGreater(mask_iou, 0.995)
                self.assertLess(rgb_mae, 6)
                self.assertLess(hue_degrees, 3)
                self.assertGreater(actual_mask.mean(), 0.10)
                self.assertLess(actual_mask.mean(), 0.95)


if __name__ == '__main__':
    unittest.main()
