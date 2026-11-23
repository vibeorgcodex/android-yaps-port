#!/usr/bin/env python3
"""Measure the positive Home pill in independent iPhone and Android compositor frames."""
import argparse
import hashlib
import json
import re
import runpy
from pathlib import Path

import numpy as np
from PIL import Image


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def to_ink(image):
    # The white ink sits on coloured glass. A pure luminance threshold would
    # count the blue-tinted material over a pale movie poster as a letter.
    rgb = np.asarray(image.convert("RGB"), dtype=float)
    return (rgb.min(axis=2) > 170) & (rgb.max(axis=2) - rgb.min(axis=2) < 30)


def locate(android, ios):
    # Cross-correlate only the interior of the button. Its outer edges are measured
    # separately, so the location of the white ink does not define the capsule bounds.
    target = to_ink(ios.resize((155, 56), Image.Resampling.LANCZOS).crop((22, 15, 136, 42))).astype(float)
    mask = to_ink(android).astype(float)
    h, w = target.shape
    integral = np.pad(mask.cumsum(axis=0).cumsum(axis=1), ((1, 0), (1, 0)))
    count = integral[h:, w:] - integral[:-h, w:] - integral[h:, :-w] + integral[:-h, :-w]
    centred = target - target.mean()
    norm = np.sqrt(np.maximum(0, count - count**2 / target.size)) * np.linalg.norm(centred)
    signal = np.fft.rfft2(mask)
    template = np.fft.rfft2(centred, s=mask.shape, axes=(0, 1))
    match = np.fft.irfft2(signal * template.conj(), s=mask.shape, axes=(0, 1))
    correlation = match[:count.shape[0], :count.shape[1]] / np.maximum(norm, 1)
    y, x = np.unravel_index(correlation.argmax(), correlation.shape)
    return (int(x - 14), int(y - 7)), round(float(correlation[y, x]), 4)


def material_bounds(image, estimate, scale):
    # Midpoints of the curved edges and middle runs of the horizontal edges avoid
    # lettering and cover texture. Pick the strongest two-sided RGB step at each edge.
    array = np.asarray(image.convert("RGB"), dtype=float)
    left, top, right, bottom = estimate
    mid = (top + bottom) / 2

    def strongest(axis, edge, start, end):
        rows = array.swapaxes(0, 1) if axis == 0 else array
        sample = rows[:, round(start):round(end), :]
        radius = 3 * scale
        positions = range(round(edge) - radius, round(edge) + radius + 1)
        def strength(p):
            before = sample[p-scale:p].mean(axis=0)
            after = sample[p:p+scale].mean(axis=0)
            return np.abs(after - before).mean()
        return max(positions, key=strength)

    return [strongest(0, left, mid - scale, mid + scale),
            strongest(1, top, left + 24*scale, right - 24*scale),
            strongest(0, right, mid - scale, mid + scale),
            strongest(1, bottom, left + 24*scale, right - 24*scale)]


def measure(image, bounds, scale):
    chip = image.crop(bounds)
    ink = to_ink(chip)
    width, height = chip.width / scale, chip.height / scale

    def region(x0, x1):
        y0, y1 = 5*scale, round(height*scale)-5*scale
        y, x = np.where(ink[y0:y1, x0:x1])
        if not len(x):
            raise ValueError("No foreground pixels in the expected glyph or caption area")
        return [(int(x.min())+x0)/scale, (int(y.min())+y0)/scale,
                (int(x.max())+1+x0)/scale, (int(y.max())+1+y0)/scale]

    return {"size": [width, height], "glyph_ink": region(11*scale, 40*scale),
            "caption_ink": region(40*scale, chip.width-12*scale)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("ios", type=Path, help="310×112 px crop from the named iPhone video, origin (303,484)")
    parser.add_argument("android", type=Path, help="402×874 screenshot from the feedback-save scope")
    parser.add_argument("transcript", type=Path, help="instrumentation output from the same Android run")
    parser.add_argument("--apk", required=True, type=Path)
    parser.add_argument("--android-framebuffer", nargs=2, type=int, required=True,
                        help="physical display before UiAutomation scales it into the viewport")
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    ios = Image.open(args.ios).convert("RGB")
    registration = {}
    normalized = runpy.run_path(str(Path(__file__).with_name("check-visual-transitions.py")))["normalized"]
    android = normalized(args.android, (402, 874), tuple(args.android_framebuffer), registration).convert("RGB")
    if ios.size != (310, 112) or registration[args.android.name]["bitmap_size_px"] != (402, 874):
        parser.error("Expected the fixed source crop and the Android reference profile at 1 px/dp")
    measured = re.search(r"width px open/mid/closed=(\d+)", args.transcript.read_text())
    if measured is None:
        parser.error("Android instrumentation did not record the expanded width")
    width = int(measured[1])
    matrix = json.loads((args.transcript.parent / "matrix.json").read_text())
    apk_hash = digest(args.apk)
    if not any(row["installed_sha256"] == apk_hash for row in matrix["artifacts"]):
        parser.error("Screenshot and APK must come from the same installed build")
    if not any(row.get("pass") and row.get("transcript") == args.transcript.name
               and args.android.name in row.get("screenshots", []) for row in matrix["tests"]):
        parser.error("The matrix did not capture this image from a passing feedback scenario")

    (x, y), correlation = locate(android, ios)
    ios_bounds = material_bounds(ios, (16, 16, 294, 96), 2)
    android_bounds = material_bounds(android, (x, y, x + width, y + 40), 1)
    source = measure(ios, ios_bounds, 2)
    observed = measure(android, android_bounds, 1)
    diffs = {k: [round(b-a, 1) for a,b in zip(source[k], observed[k])] for k in source}
    max_difference = max(abs(n) for field in diffs.values() for n in field)

    args.output.mkdir(exist_ok=True, parents=True)
    # Both rows have the same visual scale. Only the controls leave the private recordings.
    paired = Image.new("RGB", (max(ios_bounds[2]-ios_bounds[0], (android_bounds[2]-android_bounds[0])*2),
                               ios_bounds[3]-ios_bounds[1]+4+(android_bounds[3]-android_bounds[1])*2), "#444444")
    paired.paste(ios.crop(ios_bounds), (0, 0))
    app = android.crop(android_bounds)
    paired.paste(app.resize((app.width*2, app.height*2), Image.Resampling.NEAREST), (0, ios_bounds[3]-ios_bounds[1]+4))
    paired.save(args.output / "save-comparison.png")

    report = {
        "ios_archive": "ios-design-reference-2026-11-19-part-2.zip",
        "ios_video": "videos/10-mix-carousel-start-wave-and-player.mp4",
        "ios_frame_used": 0, "ios_save_frames_inclusive": [0, 15], "ios_pts_seconds": [0, .5],
        "ios_fps": 30, "ios_source_pixels": [804, 1748], "ios_crop_origin_px": [303,484],
        "other_save_examples_at_0s": ["ios-design-reference-2026-11-19/videos/12-search-open.mp4",
                                       "ios-design-reference-2026-11-19-part-2/videos/08-book-reader-open-scroll-controls.mp4",
                                       "ios-design-reference-2026-11-19-part-2/videos/09-video-player-open-and-seek.mp4"],
        "ios_frame_with_recommend_caption_found": False, "ios_crop_sha256": digest(args.ios),
        "ios_commit": "44c5135b958609d22313bf7e31fbb0e9a225dc13",
        "swift_layout_pt": {"height": 40, "icon": [16,10,36,30], "text_starts_at": 42, "trailing_inset": 20},
        "android_frame": args.android.name, "android_frame_sha256": digest(args.android),
        "android_test_transcript_sha256": digest(args.transcript), "android_apk_sha256": apk_hash,
        "android_frame_registration": registration[args.android.name],
        "white_ink_min_channel_gt": 170, "white_ink_max_channel_spread_lt": 30, "ink_bounds_use_exclusive_right_and_bottom": True,
        "ios_capsule_screen_pt": [(v+base)/2 for v,base in zip(ios_bounds,[303,484,303,484])],
        "android_capsule_screen_dp": android_bounds, "android_view_width_px": width,
        "text_and_glyph_location_correlation": correlation,
        "ios_capsule_local_pt": source, "android_capsule_local_dp": observed, "android_minus_ios": diffs,
        "local_geometry_tolerance_pt": 3, "max_local_difference_pt": max_difference,
        "passed": correlation >= .65 and max_difference <= 3 and abs(observed["size"][0] - width) <= 1
    }
    (args.output / "measurement.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
    print(f"Registration={correlation:.3f}, max local edge difference={max_difference:g} pt; passed={report['passed']}")
    return 0 if report["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
