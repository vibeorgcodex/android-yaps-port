#!/usr/bin/env python3
"""Measure screenshot differences after explicit crop/registration. Exit 1 on any difference."""
import argparse
import hashlib
import io
import json
import sys
from pathlib import Path

from PIL import Image, ImageChops, ImageCms, ImageOps, ImageStat


ARCHIVE_FRAMES = {
    "home": "01-home.jpg",
    "music": "06-music-top.jpg",
    "cinema": "07-kinopoisk-top.jpg",
    "books": "08-books-top.jpg",
    "collection": "09-collection-top.jpg",
    "search-keyboard": "14-search-empty-keyboard.jpg",
    "search-loaded": "03-search-results-loaded.jpg", "search-browse": "04-search-results-browse.jpg",
    "wave-playing": "06-main-wave-playing.jpg", "drum-left": "07-wave-drum-left.jpg",
    "station-playing": "08-station-playing.jpg", "station-next": "09-another-station-playing.jpg",
    "mini-next": "11-mini-player-next.jpg", "mini-previous": "12-mini-player-previous.jpg",
    "cinema-before": "13-cinema-promo-0.jpg", "cinema-after": "13-cinema-promo-1.jpg",
    "books-before": "14-books-promo-0.jpg", "books-after": "14-books-promo-1.jpg",
    "reader-before": "15-reader-open.jpg", "reader-after": "16-reader-chrome-toggle.jpg",
    "video-playing": "17-video-playing.jpg", "video-seek": "18-video-controls-seek.jpg",
    "mix-wave": "19-mix-wave-card.jpg", "mix-playing": "20-mix-wave-playing.jpg",
    "player-from-mix": "21-player-from-mix.jpg",
}


def read_frame(path):
    path = Path(path)
    with Image.open(path) as image:
        if image.format not in ("PNG", "JPEG"):
            raise ValueError(f"{path} is not a PNG or JPEG")
        file_format = image.format
        pixels = ImageOps.exif_transpose(image).convert("RGBA")
        profile = image.info.get("icc_profile")
        if profile:
            source = ImageCms.ImageCmsProfile(io.BytesIO(profile))
            rgb = ImageCms.profileToProfile(
                pixels.convert("RGB"), source, ImageCms.createProfile("sRGB"), outputMode="RGB"
            )
            rgb.putalpha(pixels.getchannel("A"))
            pixels = rgb
        return pixels, {
            "file_sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
            "size_px": pixels.size,
            "format": file_format,
            "source_color": "embedded ICC" if profile else "sRGB assumed",
        }


def validate_crop(crop, width, height, name):
    left, top, right, bottom = crop
    if not (0 <= left < right <= width and 0 <= top < bottom <= height):
        raise ValueError(f"{name} crop {crop} is outside the {width}×{height} frame")


def compositor_crop(image, viewport, crop, framebuffer=None):
    """Map a logical Android viewport into a centered, aspect-fit screencap."""
    width, height = viewport
    logical = crop or (0, 0, width, height)
    validate_crop(logical, width, height, "Android viewport")
    frame_width, frame_height = framebuffer or image.size
    scale = min(frame_width / width, frame_height / height)
    x_origin = (frame_width - width * scale) / 2
    y_origin = (frame_height - height * scale) / 2
    left, top, right, bottom = logical
    return (round(x_origin + left * scale), round(y_origin + top * scale),
            round(x_origin + right * scale), round(y_origin + bottom * scale))


def compare(reference, candidate, ios_crop, android_crop, viewport, resize, ios_rotate=0, regions=None):
    expected, ios_frame = read_frame(reference)
    observed, android_frame = read_frame(candidate)
    original_width, original_height = expected.size
    if ios_rotate:
        expected = expected.rotate(ios_rotate, expand=True)
    if viewport:
        android_crop = compositor_crop(observed, viewport, android_crop)
    ios_crop = ios_crop or (0, 0, expected.width, expected.height)
    android_crop = android_crop or (0, 0, observed.width, observed.height)
    validate_crop(ios_crop, expected.width, expected.height, "iOS")
    validate_crop(android_crop, observed.width, observed.height, "Android")
    expected = expected.crop(ios_crop)
    observed = observed.crop(android_crop)
    resampled = expected.size != observed.size
    if resampled:
        if not resize:
            raise ValueError(f"registered sizes differ ({expected.size} vs {observed.size}); "
                             "use matching crops or enable --resize-android")
        scale = expected.width / observed.width
        # Each rounded compositor crop boundary can drift by half an input pixel.
        if abs(observed.height * scale - expected.height) > 2 * max(1, scale):
            raise ValueError("registered regions have different aspect ratios; crop them before resizing")
        observed = observed.resize(expected.size, Image.Resampling.LANCZOS)
    difference = ImageChops.difference(expected, observed)
    red, green, blue, alpha = difference.split()
    largest_channel_delta = ImageChops.lighter(
        ImageChops.lighter(red, green), ImageChops.lighter(blue, alpha)
    )
    total = expected.width * expected.height
    histogram = largest_channel_delta.histogram()
    unequal = total - histogram[0]
    bounds = largest_channel_delta.getbbox()
    if bounds:
        left, top, _, _ = ios_crop
        x0, y0, x1, y1 = bounds
        x0, y0, x1, y1 = x0 + left, y0 + top, x1 + left, y1 + top
        if ios_rotate == 90:
            bounds = (original_width - y1, x0, original_width - y0, x1)
        elif ios_rotate == 180:
            bounds = (original_width - x1, original_height - y1, original_width - x0, original_height - y0)
        elif ios_rotate == 270:
            bounds = (y0, original_height - x1, y1, original_height - x0)
        else:
            bounds = (x0, y0, x1, y1)
    regional = {}
    for name, box in (regions or {}).items():
        x0, y0, x1, y1 = box
        left, top = ios_crop[:2]
        local = (x0 - left, y0 - top, x1 - left, y1 - top)
        validate_crop(local, expected.width, expected.height, name)
        patch = difference.crop(local)
        pixels = patch.width * patch.height
        regional[name] = {"ios_box_px": box, "pixels": pixels,
                          "mean_absolute_rgb_delta": sum(ImageStat.Stat(patch).mean[:3]) / 3,
                          "percent_with_max_channel_delta_at_most_16":
                              100 * sum(largest_channel_delta.crop(local).histogram()[:17]) / pixels}
    return {
        **({"regions": regional} if regional else {}),
        "ios_source": ios_frame,
        "ios_rotation_counterclockwise_degrees": ios_rotate,
        "android_source": android_frame,
        "ios_crop_px": ios_crop,
        "android_crop_px": android_crop,
        "android_resampled": resampled,
        "width_px": expected.width,
        "height_px": expected.height,
        "pixels_compared": total,
        "pixels_different": unequal,
        "exact_match_percent": 100 * (total - unequal) / total,
        "pixels_with_max_channel_delta_at_most_percent": {
            str(limit): 100 * sum(histogram[:limit + 1]) / total for limit in (2, 8, 16)
        },
        "mean_absolute_rgb_delta": sum(ImageStat.Stat(difference).mean[:3]) / 3,
        "max_channel_delta": largest_channel_delta.getextrema()[1],
        "difference_bounds_original_px": bounds,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("ios", type=Path, help="reference PNG/JPEG, frame directory, or user archive directory")
    parser.add_argument("android", type=Path, help="Android PNG/JPEG or directory with matching state names")
    box = ("LEFT", "TOP", "RIGHT", "BOTTOM")
    parser.add_argument("--crop", nargs=4, metavar=box, type=int, help="shared crop in original pixels")
    parser.add_argument("--ios-crop", nargs=4, metavar=box, type=int, help="independent crop in iOS pixels")
    parser.add_argument("--ios-rotate", type=int, choices=(0, 90, 180, 270), default=0,
                        help="rotate iOS counterclockwise before cropping, e.g. 90 for the part-2 movie")
    parser.add_argument("--android-crop", nargs=4, metavar=box, type=int,
                        help="independent crop in Android pixels or logical units with --android-viewport")
    parser.add_argument("--android-viewport", nargs=2, metavar=("WIDTH", "HEIGHT"), type=int,
                        help="logical Android viewport for correcting a centered aspect-fit screen capture")
    parser.add_argument("--resize-android", action="store_true",
                        help="resample a registered Android crop to the reference resolution")
    parser.add_argument("--apk", type=Path, help="identify the tested Android build by its SHA-256")
    parser.add_argument("--region", nargs=5, action="append", default=[],
                        metavar=("NAME", *box), help="report a labeled subregion in registered iOS pixels")
    parser.add_argument("--archive", nargs="+", metavar="STATE", choices=ARCHIVE_FRAMES,
                        help="select corresponding states from the supplied iOS screenshot archive")
    args = parser.parse_args()
    regions = {}
    for name, *coordinates in args.region:
        if name in regions:
            parser.error(f"duplicate region {name}")
        try:
            regions[name] = tuple(map(int, coordinates))
        except ValueError:
            parser.error("--region coordinates must be integers")
    if args.crop and (args.ios_crop or args.android_crop or args.android_viewport):
        parser.error("--crop is incompatible with separate crops or Android viewport registration")
    if args.android_viewport and any(size <= 0 for size in args.android_viewport):
        parser.error("--android-viewport requires positive dimensions")

    if args.archive:
        if not (args.ios / "screenshots").is_dir() or not args.android.is_dir():
            parser.error("--archive expects the iOS archive root and an Android frame directory")
        pairs = [(state, args.ios / "screenshots" / ARCHIVE_FRAMES[state], args.android / f"{state}.png")
                 for state in args.archive]
    elif args.ios.is_dir() and args.android.is_dir():
        references = sorted(path for path in args.ios.iterdir() if path.suffix.lower() in (".jpg", ".jpeg", ".png"))
        pairs = [(reference.name, reference, args.android / f"{reference.stem}.png") for reference in references]
    elif args.ios.is_file() and args.android.is_file():
        pairs = [(args.ios.name, args.ios, args.android)]
    else:
        parser.error("provide two image files or two frame directories")
    if not pairs:
        parser.error("no reference frames found")

    rows = {}
    passed = True
    for state, reference, candidate in pairs:
        try:
            row = compare(reference, candidate, args.ios_crop or args.crop, args.android_crop or args.crop,
                          args.android_viewport, args.resize_android, args.ios_rotate, regions)
            passed &= row["pixels_different"] == 0
        except (OSError, ValueError, ImageCms.PyCMSError) as error:
            row = {"error": str(error)}
            passed = False
        rows[state] = row

    apk = {}
    if args.apk:
        if not args.apk.is_file():
            parser.error(f"APK missing: {args.apk}")
        digest = hashlib.sha256()
        with args.apk.open("rb") as handle:
            for block in iter(lambda: handle.read(1024 * 1024), b""):
                digest.update(block)
        apk["android_apk_sha256"] = digest.hexdigest()
    print(json.dumps({**apk, "color_space": "sRGB", "crop_px": args.crop,
                      "android_viewport": args.android_viewport, "exact_match": passed,
                      "screens": rows}, indent=2))
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main())
