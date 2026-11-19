#!/usr/bin/env python3
"""Compare continuity of service artwork across the 62 pt top safe-area boundary."""
import argparse
import hashlib
import importlib.util
import json
import sys
from pathlib import Path

import numpy as np
from PIL import Image

spec = importlib.util.spec_from_file_location("registered_transitions", Path(__file__).with_name("check-visual-transitions.py"))
frames = importlib.util.module_from_spec(spec)
spec.loader.exec_module(frames)

SCREENS = {"cinema": "07-kinopoisk-top.jpg", "books": "08-books-top.jpg"}
SIDES = {"left": (0, 100), "right": (302, 402)}


def measure(array, x0, x1):
    # These lateral samples exclude the clock, system icons, island, avatar and category pills.
    band = array[40:60, x0:x1]
    before = array[59:62, x0:x1].mean(axis=0)
    below = array[62:66, x0:x1].mean(axis=0)
    upper_bright = band.max(axis=2)
    lower_bright = below.max(axis=1)
    jump = np.abs(before - below).max(axis=1)
    upper_fill, lower_fill = (upper_bright > 10).mean(), (lower_bright > 10).mean()
    lower_mean = float(lower_bright.mean())
    # A uniformly dark cover cannot reveal whether the same cover continues above the bar.
    informative = lower_mean >= 16 and lower_fill >= .65
    tolerance = max(12., lower_mean * .20)
    enough_color = upper_fill >= .65 * lower_fill and upper_bright.mean() >= .4 * lower_mean
    median, p90 = np.percentile(jump, (50, 90))
    smooth = median <= tolerance and p90 <= 2 * tolerance
    return {
        "band_mean_rgb": np.round(band.mean(axis=(0, 1)), 2).tolist(),
        "below_mean_rgb": np.round(below.mean(axis=0), 2).tolist(),
        "band_nonblack_fraction": round(float(upper_fill), 4), "below_nonblack_fraction": round(float(lower_fill), 4),
        "seam_median_max_channel_jump": round(float(median), 3), "seam_p90_max_channel_jump": round(float(p90), 3),
        "seam_median_limit": round(tolerance, 3), "texture_below_boundary": bool(informative),
        "visible_band": bool(enough_color), "smooth_boundary": bool(smooth),
        "pass": bool(informative and enough_color and smooth),
    }


def run(reference, candidate):
    ios, android = [np.asarray(image, dtype=np.float32) for image in (reference, candidate)]
    rows = {}
    for name, (start, end) in SIDES.items():
        expected, observed = [measure(frame, start, end) for frame in (ios, android)]
        rows[name] = {"x_range_pt": [start, end], "ios": expected, "candidate": observed,
                      "palette_rgb_mae_information_only": round(float(np.abs(ios[40:60, start:end] - android[40:60, start:end]).mean()), 3)}
    passed = all(row[platform]["pass"] for row in rows.values() for platform in ("ios", "candidate"))
    return {"sides": rows, "mean_candidate_seam_median": round(float(np.mean(
        [row["candidate"]["seam_median_max_channel_jump"] for row in rows.values()])), 3), "pass": passed}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path, help="extracted first iOS archive")
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--android", type=Path, help="capture-android.py reference profile frame directory")
    source.add_argument("--calibrate", action="store_true", help="run reference and negative controls")
    parser.add_argument("--apk", type=Path, help="identify the tested APK")
    args = parser.parse_args()
    report = {"mode": "ios-calibration" if args.calibrate else "android", "logical_viewport_pt": frames.VIEWPORT,
              "band_y_pt": [40, 60], "above_boundary_y_pt": [59, 62], "below_boundary_y_pt": [62, 66], "screens": {}}
    if args.apk:
        if args.calibrate or not args.apk.is_file():
            parser.error("--apk requires an existing file and --android")
        digest = hashlib.sha256()
        with args.apk.open("rb") as handle:
            for block in iter(lambda: handle.read(1024 * 1024), b""):
                digest.update(block)
        report["android_apk_sha256"] = digest.hexdigest()
    for name, filename in SCREENS.items():
        try:
            ref = frames.normalized(args.archive / "screenshots" / filename)
            path = None if args.calibrate else args.android / (name + ".png")
            candidate = ref if path is None else frames.normalized(path, frames.VIEWPORT)
            row = run(ref, candidate)
            if args.calibrate:
                black = ref.copy()
                black.paste((0, 0, 0), (0, 0, 402, 62))
                failed = run(ref, black)
                row["rejects_black_band_on_both_sides"] = all(not item["candidate"]["pass"] for item in failed["sides"].values())
                r, g, b = ref.split()
                alternate = Image.merge("RGB", (b, r, g))
                row["accepts_different_continuous_palette"] = run(ref, alternate)["pass"]
                row["pass"] &= row["rejects_black_band_on_both_sides"] and row["accepts_different_continuous_palette"]
            else:
                row["frame_sha256"] = hashlib.sha256(path.read_bytes()).hexdigest()
            report["screens"][name] = row
        except (OSError, ValueError) as error:
            report["screens"][name] = {"error": str(error), "pass": False}
    report["pass"] = all(row["pass"] for row in report["screens"].values())
    print(json.dumps(report, indent=2))
    return 0 if report["pass"] else 1


if __name__ == "__main__":
    sys.exit(main())
