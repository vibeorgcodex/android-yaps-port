import importlib.util
from pathlib import Path
import tempfile
import unittest

from PIL import Image


spec = importlib.util.spec_from_file_location(
    "transitions", Path(__file__).with_name("check-visual-transitions.py")
)
transitions = importlib.util.module_from_spec(spec)
spec.loader.exec_module(transitions)


class FrameRegistration(unittest.TestCase):
    def test_viewport_preserves_content_and_excludes_letterboxing(self):
        viewport = (402, 874)
        cases = [
            ((402, 874), (800, 1600), (16, 0, 386, 874)),
            ((800, 1600), None, (32, 0, 768, 1600)),
            ((402, 874), (804, 1748), (0, 0, 402, 874)),
        ]
        for bitmap, framebuffer, expected in cases:
            with self.subTest(bitmap=bitmap, framebuffer=framebuffer), tempfile.TemporaryDirectory() as tmp:
                path = Path(tmp, "fixture.png")
                source = Image.new("RGB", bitmap, "black")
                source.paste("white", expected)
                source.save(path)
                registration = {}
                actual = transitions.normalized(path, viewport, framebuffer, registration)
                self.assertEqual(registration[path.name]["bitmap_crop_px"], expected)
                self.assertEqual(registration[path.name]["framebuffer_size_px"], framebuffer or bitmap)
                self.assertEqual(actual.size, viewport)
                self.assertEqual(actual.getextrema(), ((255, 255),) * 3)


if __name__ == "__main__":
    unittest.main()
