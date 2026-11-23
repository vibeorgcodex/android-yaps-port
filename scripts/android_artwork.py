"""Size and decoded-quality gates for static Android 8 artwork. Requires only Pillow."""
from dataclasses import dataclass
from pathlib import Path
import os
import shutil
import tempfile

from PIL import Image, ImageChops, ImageOps, features

EXTENSIONS = {'JPEG': 'jpg', 'PNG': 'png', 'WEBP': 'webp', 'GIF': 'gif', 'BMP': 'bmp'}
MIN_SAVING_BYTES = 256
MIN_SSIM = 0.995


@dataclass(frozen=True)
class ArtworkResult:
    ext: str
    source_bytes: int
    output_bytes: int
    encoding: str
    ssim: float
    alpha_max_error: int

    @property
    def optimized(self):
        return self.encoding != 'original'


def _tile_ssim(a, b):
    """Luminance SSIM in an 8-bit patch, using population means and variances."""
    n = len(a)
    sx, sy = sum(a), sum(b)
    xx = sum(x * x for x in a) * n - sx * sx
    yy = sum(y * y for y in b) * n - sy * sy
    xy = sum(x * y for x, y in zip(a, b)) * n - sx * sy
    c1, c2 = (2.55 * n) ** 2, (7.65 * n) ** 2
    return ((2 * sx * sy + c1) * (2 * xy + c2)
            / ((sx * sx + sy * sy + c1) * (xx + yy + c2)))


def _sample_ssim(a, b):
    # Inspect all low-frequency areas and a uniform 9×9 grid at original pixel scale.
    a, b = a.convert('L'), b.convert('L')
    small_a = a.copy()
    small_a.thumbnail((144, 144), Image.Resampling.LANCZOS)
    small_b = b.copy()
    small_b.thumbnail((144, 144), Image.Resampling.LANCZOS)
    tile = 16
    coarse = [(x, y, min(x + tile, small_a.width), min(y + tile, small_a.height))
              for y in range(0, small_a.height, tile) for x in range(0, small_a.width, tile)]
    xs = sorted({round(i * max(0, a.width - tile) / 8) for i in range(9)})
    ys = sorted({round(i * max(0, a.height - tile) / 8) for i in range(9)})
    native = [(x, y, min(x + tile, a.width), min(y + tile, a.height)) for x in xs for y in ys]
    values = []
    for first, second, boxes in ((small_a, small_b, coarse), (a, b, native)):
        scores = [_tile_ssim(first.crop(box).tobytes(), second.crop(box).tobytes()) for box in boxes]
        # A damaged patch should not disappear in the image-wide mean.
        if min(scores) < 0.965:
            return min(scores)
        values.append(sum(scores) / len(scores))
    return min(values)


def _graphics(image):
    if image.getcolors(256) is not None:
        return True
    luminance = image.convert('L')
    hist = ImageChops.difference(luminance, ImageChops.offset(luminance, 1, 0)).histogram()
    # Broad flat backgrounds and sharp lettering are common on logos and book covers.
    return sum(hist[:2]) > image.width * image.height * 0.48


def _accept_photo(image, decoded):
    diff = ImageChops.difference(image, decoded)
    hist = diff.histogram()
    pixels = image.width * image.height
    for start in (0, 256, 512):
        channel = hist[start:start + 256]
        if sum(i * n for i, n in enumerate(channel)) > 1.5 * pixels or sum(channel[13:]) > 0.012 * pixels:
            return 0.0
    return _sample_ssim(image, decoded)


def _webp_color(im):
    if im.info.get('icc_profile'):
        return im.mode in ('RGB', 'RGBA', 'P')
    if im.format == 'PNG':
        # Untagged WebP is displayed in sRGB. PNG also supports calibrated RGB
        # via gAMA/cHRM without a transferable ICC profile.
        if abs(im.info.get('gamma', 0.45455) - 0.45455) > 0.00010:
            return False
        srgb = (0.3127, 0.3290, 0.640, 0.330, 0.300, 0.600, 0.150, 0.060)
        xy = im.info.get('chromaticity', srgb)
        if len(xy) != 8 or any(abs(a - b) > 0.0001 for a, b in zip(xy, srgb)):
            return False
    return True


def optimize_image(source, destination):
    """Atomically write the smallest accepted artwork, returning its real file extension.

    Source and destination may be the same staging file. A retained original is copied
    byte-for-byte; animations and existing WebPs are never generation-recompressed.
    """
    source, destination = Path(source), Path(destination)
    size = source.stat().st_size
    destination.parent.mkdir(parents=True, exist_ok=True)
    with Image.open(source) as im:
        ext = EXTENSIONS.get(im.format)
        if not ext:
            raise ValueError('Unsupported Android artwork input')
        result = ArtworkResult(ext, size, size, 'original', 1.0, 0)
        ceiling = size - max(MIN_SAVING_BYTES, (size + 9) // 10)
        candidate = (im.format in ('JPEG', 'PNG', 'BMP') and size >= 1024
                     and im.mode in ('1', 'L', 'LA', 'P', 'RGB', 'RGBA')
                     and getattr(im, 'n_frames', 1) == 1 and max(im.size) <= 16383
                     and im.width * im.height <= 16_000_000 and _webp_color(im) and features.check('webp'))
        with tempfile.TemporaryDirectory(prefix='.artwork-', dir=destination.parent) as directory:
            best = None
            if candidate:
                upright = ImageOps.exif_transpose(im)
                has_alpha = upright.mode in ('LA', 'RGBA') or 'transparency' in upright.info
                pixels = upright.convert('RGBA' if has_alpha else 'RGB')
                alpha = has_alpha and pixels.getchannel('A').getextrema()[0] < 255
                if has_alpha and not alpha:
                    pixels = pixels.convert('RGB')
                pixel_mode = pixels.mode
                exact_only = alpha or im.mode in ('1', 'P') or _graphics(pixels)
                options = ([('lossless-webp', {'lossless': True, 'quality': 82, 'exact': True})]
                           if im.format != 'JPEG' or exact_only else [])
                if not exact_only:
                    options += [('lossy-webp', {'quality': q}) for q in (91, 96, 99)]
                icc = im.info.get('icc_profile') or b''
                for number, (encoding, settings) in enumerate(options):
                    encoded = Path(directory) / f'{number}.webp'
                    pixels.save(encoded, format='WEBP', method=4, icc_profile=icc, **settings)
                    length = encoded.stat().st_size
                    if length > ceiling or length >= result.output_bytes:
                        continue
                    with Image.open(encoded) as packed:
                        if packed.size != pixels.size or (packed.info.get('icc_profile') or b'') != icc:
                            continue
                        decoded = packed.convert(pixel_mode)
                    if encoding == 'lossless-webp':
                        if any(ch.getextrema()[1] != 0 for ch in ImageChops.difference(pixels, decoded).split()):
                            continue
                        score = 1.0
                    else:
                        score = _accept_photo(pixels, decoded)
                        if score < MIN_SSIM:
                            continue
                    result = ArtworkResult('webp', size, length, encoding, score, 0)
                    best = encoded
                    if encoding == 'lossy-webp':
                        break
            if best:
                os.replace(best, destination)
            elif source.resolve() != destination.resolve():
                copy = Path(directory) / 'unchanged'
                shutil.copyfile(source, copy)
                os.replace(copy, destination)
    return result
