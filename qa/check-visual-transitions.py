#!/usr/bin/env python3
"""Check swipe response and stationary controls at the iPhone recording viewport."""
import argparse
import hashlib
import importlib.util
import json
import subprocess
import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageChops, ImageDraw, ImageFilter

# Reuse the color profile conversion and SurfaceFlinger letterbox registration.
spec = importlib.util.spec_from_file_location("parity_images", Path(__file__).with_name("compare-ios-android.py"))
images = importlib.util.module_from_spec(spec)
spec.loader.exec_module(images)

VIEWPORT = (402, 874)
# Rectangles are in iOS points and exclude clocks, the Dynamic Island and system bars.
AVATAR = (343, 71, 380, 107)
TAB_TILE = {"cinema": (186, 788, 216, 818), "books": (260, 788, 290, 818),
            "music": (113, 788, 143, 818)}
# Recorded scenarios differ in media type, so only a lower bound on changed area is imposed.
CASES = {
    "books": (("14-books-promo-0", "14-books-promo-1"), (105, 150, 295, 425), .12,
              {"profile": AVATAR, "active_tab": TAB_TILE["books"]}),
    "cinema": (("13-cinema-promo-0", "13-cinema-promo-1"), (60, 513, 342, 564), .045,
               {"profile": AVATAR, "active_tab": TAB_TILE["cinema"]}),
    "drum": (("06-main-wave-playing", "07-wave-drum-left"), (10, 558, 390, 698), .12,
             {"profile": AVATAR, "active_tab": TAB_TILE["music"]}),
    "mini": (("11-mini-player-next", "12-mini-player-previous"), (99, 717, 239, 769), .025,
             {"profile": AVATAR, "active_tab": TAB_TILE["music"]}),
    "reader": (("15-reader-open", "16-reader-chrome-toggle"), (20, 140, 382, 704), .045,
               {"close": (25, 63, 47, 85), "notes": (66, 807, 94, 836),
                "bookmark": (145, 809, 174, 836), "font": (227, 807, 255, 836),
                "search": (306, 807, 335, 836)}),
}


def normalized(path, viewport=None, framebuffer=None, registration=None):
    frame = images.read_frame(path)[0].convert("RGB")
    bitmap_size = frame.size
    physical_size = framebuffer or bitmap_size
    physical_crop = (0, 0, *physical_size)
    crop = (0, 0, frame.width, frame.height)
    if viewport:
        if abs(viewport[0] / viewport[1] - VIEWPORT[0] / VIEWPORT[1]) * VIEWPORT[1] >= 1:
            raise ValueError("Android logical viewport must match the aspect of 402×874 pt")
        physical_crop = images.compositor_crop(frame, viewport, None, physical_size)
        # UiAutomation can scale the whole display into a bitmap with a different aspect ratio.
        sx, sy = frame.width / physical_size[0], frame.height / physical_size[1]
        crop = tuple(round(v * s) for v, s in zip(physical_crop, (sx, sy, sx, sy)))
        images.validate_crop(crop, frame.width, frame.height, "Android bitmap")
        frame = frame.crop(crop)
    elif abs(frame.width / frame.height - VIEWPORT[0] / VIEWPORT[1]) * VIEWPORT[1] >= 1:
        raise ValueError(f"{path} needs --android-viewport for letterbox registration")
    if registration is not None:
        registration[path.name] = {"bitmap_size_px": bitmap_size, "framebuffer_size_px": physical_size,
                                   "bitmap_crop_px": crop, "framebuffer_crop_px": physical_crop,
                                   "logical_viewport_px": viewport}
    return frame.resize(VIEWPORT, Image.Resampling.LANCZOS)


def edges(frame):
    gray = frame.convert("L")
    # A local high-pass removes the changing material behind service tab glyphs.
    return np.asarray(gray, dtype=np.float32) - np.asarray(gray.filter(ImageFilter.GaussianBlur(2)), dtype=np.float32)


def locate(expected, observed, box, radius=12):
    x, y, right, bottom = box
    template = expected[y:bottom, x:right].copy()
    template -= template.mean()
    norm = np.linalg.norm(template)
    if norm / np.sqrt(template.size) < 4:
        return {"dx_pt": 0, "dy_pt": 0, "correlation": 0, "error": "no anchor texture"}
    area = observed[y - radius:bottom + radius, x - radius:right + radius]
    candidates = np.lib.stride_tricks.sliding_window_view(area, template.shape)
    centered = candidates - candidates.mean(axis=(-2, -1), keepdims=True)
    norms = np.sqrt(np.sum(centered * centered, axis=(-2, -1)))
    correlations = np.sum(centered * template, axis=(-2, -1)) / np.maximum(norms * norm, .01)
    dy, dx = np.unravel_index(correlations.argmax(), correlations.shape)
    return {"dx_pt": int(dx - radius), "dy_pt": int(dy - radius),
            "correlation": round(float(correlations[dy, dx]), 4)}


def passes(match, distance):
    return max(abs(match["dx_pt"]), abs(match["dy_pt"])) <= distance and match["correlation"] >= .55


def motion(pair, box):
    a, b = [np.asarray(frame.crop(box), dtype=np.int16) for frame in pair]
    difference = np.abs(a - b)
    return {"fraction_changed": round(float((difference.max(axis=2) > 24).mean()), 5),
            "mean_absolute_rgb_delta": round(float(difference.mean()), 3)}


def check(references, candidates, case):
    _, moving, fraction, anchors = CASES[case]
    reference_motion, actual_motion = [motion(pair, moving) for pair in (references, candidates)]
    output = {"motion_roi_pt": moving, "minimum_fraction_changed": fraction,
              "ios_motion": reference_motion, "observed_motion": actual_motion, "anchors": {}}
    ok = min(actual_motion["fraction_changed"], reference_motion["fraction_changed"]) >= fraction
    ref_edges = [edges(frame) for frame in references]
    cand_edges = [edges(frame) for frame in candidates]
    for name, box in anchors.items():
        placement = [locate(first, second, box) for first, second in zip(ref_edges, cand_edges)]
        # Track the actual control where it was found in the first candidate.
        dx, dy = placement[0]["dx_pt"], placement[0]["dy_pt"]
        tracked_box = tuple(coordinate + offset for coordinate, offset in zip(box, (dx, dy, dx, dy)))
        drift = locate(cand_edges[0], cand_edges[1], tracked_box)
        ios_drift = locate(ref_edges[0], ref_edges[1], box)
        drift_error = max(abs(drift[key] - ios_drift[key]) for key in ("dx_pt", "dy_pt"))
        passed = (all(passes(match, 4) for match in placement) and drift_error <= 2
                  and min(drift["correlation"], ios_drift["correlation"]) >= .55)
        output["anchors"][name] = {"reference_box_pt": box, "ios_to_candidate": placement,
                                    "ios_transition": ios_drift, "candidate_transition": drift,
                                    "max_drift_error_pt": drift_error, "pass": passed}
        ok &= passed
    output["pass"] = ok
    return output


def negative_controls(refs, case):
    _, _, _, anchors = CASES[case]
    shifted = ImageChops.offset(refs[1], 8, 0)
    # Occlude a visible control in both states, including the local search window.
    x0, y0, x1, y1 = next(iter(anchors.values()))
    clipped = [frame.copy() for frame in refs]
    for frame in clipped:
        ImageDraw.Draw(frame).rectangle((x0 - 16, y0 - 16, x1 + 16, y1 + 16), fill="black")
    return {
        "rejects_frozen_content": not check(refs, (refs[0], refs[0]), case)["pass"],
        "rejects_8pt_displacement": not check(refs, (refs[0], shifted), case)["pass"],
        "rejects_occluded_control": not check(refs, clipped, case)["pass"],
    }


RECORDINGS = {
    "books": "07-books-promo-carousel.mp4", "cinema": "06-kinopoisk-promo-carousel.mp4",
    "drum": "03-wave-drum-browse-and-play.mp4", "mini": "05-mini-player-swipe-both-directions.mp4",
    "reader": "08-book-reader-open-scroll-controls.mp4",
}


def locate_video_frames(path, refs, motion_box):
    # 5 fps is a sampling grid for finding a settled state, not a latency benchmark.
    width, height = VIEWPORT[0] // 2, VIEWPORT[1] // 2
    fps = 5
    left, top, right, bottom = (v // 2 for v in motion_box)
    crop_width, crop_height = right - left, bottom - top
    video_filter = (f"fps={fps},scale={width}:{height},format=rgb24,"
                    f"crop={crop_width}:{crop_height}:{left}:{top}")
    raw = subprocess.run(["ffmpeg", "-v", "error", "-threads", "1", "-i", str(path),
                          "-vf", video_filter, "-an", "-frames:v", "300", "-pix_fmt", "rgb24",
                          "-f", "rawvideo", "pipe:1"], check=True, capture_output=True, timeout=40).stdout
    frames = np.frombuffer(raw, dtype=np.uint8).reshape((-1, crop_height, crop_width, 3))
    if len(frames) < 2:
        raise ValueError("recording shorter than two sampled frames")
    matches = []
    for ref in refs:
        low_res = ref.resize((width, height), Image.Resampling.LANCZOS).crop((left, top, right, bottom))
        template = np.asarray(low_res, dtype=np.int16)
        errors = np.abs(frames - template).mean(axis=(1, 2, 3))
        best = int(np.argmin(errors))
        matches.append({"time_s": best / fps, "roi_rgb_mae": round(float(errors[best]), 3)})
    passed = (matches[0]["time_s"] != matches[1]["time_s"]
              and all(match["roi_rgb_mae"] <= 8 for match in matches))
    return {"recording": path.name, "sampling_fps": fps, "samples": len(frames),
            "matching_states": matches, "maximum_rgb_mae": 8, "pass": passed}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path, help="extracted second iOS archive")
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--android", type=Path, help="directory containing CASE-before.png / CASE-after.png")
    source.add_argument("--calibrate", action="store_true", help="verify reference pairs without an Android run")
    parser.add_argument("--recordings", action="store_true",
                        help="also locate both iOS reference states in the corresponding video with FFmpeg")
    parser.add_argument("--apk", type=Path, help="identify the tested Android build by its SHA-256")
    parser.add_argument("--cases", nargs="+", choices=CASES, default=tuple(CASES))
    parser.add_argument("--android-viewport", type=int, nargs=2, metavar=("WIDTH", "HEIGHT"))
    parser.add_argument("--android-framebuffer", type=int, nargs=2, metavar=("WIDTH", "HEIGHT"),
                        help="physical display size before UiAutomation resized the composed frame")
    args = parser.parse_args()
    viewport = args.android_viewport
    if viewport and (args.calibrate or min(viewport) <= 0):
        parser.error("a positive logical viewport can only be supplied with --android")
    if args.android_framebuffer and (not viewport or min(args.android_framebuffer) <= 0):
        parser.error("a positive --android-framebuffer requires --android-viewport")
    result = {"mode": "ios-calibration" if args.calibrate else "android", "viewport_pt": VIEWPORT,
              "geometry_tolerance_pt": 4, "drift_tolerance_pt": 2, "minimum_correlation": .55, "cases": {}}
    if args.apk:
        if args.calibrate or not args.apk.is_file():
            parser.error("--apk requires --android and an APK file")
        digest = hashlib.sha256()
        with args.apk.open("rb") as handle:
            for block in iter(lambda: handle.read(1024 * 1024), b""):
                digest.update(block)
        result["android_apk_sha256"] = digest.hexdigest()
    for case in args.cases:
        try:
            sources = [args.archive / "screenshots" / (stem + ".jpg") for stem in CASES[case][0]]
            refs = [normalized(path) for path in sources]
            captures = [] if args.calibrate else [args.android / f"{case}-{suffix}.png" for suffix in ("before", "after")]
            registration = {}
            observed = refs if args.calibrate else [
                normalized(path, viewport, args.android_framebuffer, registration) for path in captures
            ]
            row = check(refs, observed, case)
            if registration:
                row["android_registration"] = registration
            row["frame_sha256"] = {path.name: hashlib.sha256(path.read_bytes()).hexdigest()
                                   for path in (*sources, *captures)}
            if args.calibrate:
                row["negative_controls"] = negative_controls(refs, case)
                row["pass"] &= all(row["negative_controls"].values())
            if args.recordings:
                row["ios_recording"] = locate_video_frames(args.archive / "videos" / RECORDINGS[case],
                                                         refs, CASES[case][1])
                row["pass"] &= row["ios_recording"]["pass"]
            result["cases"][case] = row
        except (OSError, ValueError, subprocess.SubprocessError) as err:
            result["cases"][case] = {"pass": False, "error": str(err)}
    result["pass"] = all(case["pass"] for case in result["cases"].values())
    print(json.dumps(result, indent=2))
    return 0 if result["pass"] else 1


if __name__ == "__main__":
    sys.exit(main())
