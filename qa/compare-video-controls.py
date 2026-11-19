#!/usr/bin/env python3
"""Measure two recorded film states and the iOS positions of eight transport controls."""
import argparse
import hashlib
import importlib.util
import json
from pathlib import Path
import re

import numpy as np
from PIL import ImageOps


spec = importlib.util.spec_from_file_location("transitions", Path(__file__).with_name("check-visual-transitions.py"))
transitions = importlib.util.module_from_spec(spec)
spec.loader.exec_module(transitions)

# Boxes are in the 874 × 402 landscape representation of the iPhone recording.
BOXES = {
    "close": (90, 26, 108, 43), "title": (381, 16, 516, 40),
    "back_ten": (355, 187, 380, 213), "play_pause": (427, 187, 450, 214),
    "forward_ten": (491, 187, 516, 213), "picture_in_picture": (697, 24, 722, 45),
    "cast": (746, 24, 766, 45), "more": (798, 25, 813, 44),
}


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def compare(reference, observed, framebuffer):
    registration = {}
    ios = transitions.normalized(reference).rotate(90, expand=True)
    android = transitions.normalized(observed, (402, 874), framebuffer, registration).rotate(90, expand=True)
    # Keep complete search windows for controls close to the top of the image.
    padding = 25
    first, second = [transitions.edges(ImageOps.expand(img, border=padding)) for img in (ios, android)]
    rows = {}
    for name, box in BOXES.items():
        padded = tuple(value + padding for value in box)
        match = transitions.locate(first, second, padded, radius=20)
        rows[name] = {"region_pt": box, **match, "pass": transitions.passes(match, 4)}
    difference = np.abs(np.asarray(ios, dtype=np.int16) - np.asarray(android, dtype=np.int16))
    return {"ios_frame_sha256": digest(reference), "android_frame_sha256": digest(observed),
            "registration": registration, "mean_absolute_rgb_delta": round(float(difference.mean()), 4),
            "localized": sum(row["correlation"] >= .55 for row in rows.values()),
            "within_position_tolerance": sum(row["pass"] for row in rows.values()), "controls": rows}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path, help="extracted second iOS archive")
    parser.add_argument("frames", type=Path, help="media-frames directory from the Android instrumentation suite")
    parser.add_argument("--android-framebuffer", type=int, nargs=2, required=True)
    parser.add_argument("--apk", type=Path, required=True)
    args = parser.parse_args()
    if min(args.android_framebuffer) <= 0:
        parser.error("--android-framebuffer requires positive dimensions")
    transcript = (args.frames / "media-frames.txt").read_text()
    timing = re.search(r"^film_seek_ms=(\d+) -> (\d+)$", transcript, re.M)
    if timing is None:
        parser.error("capture did not measure the native film seek")
    rows = {}
    for state, original in [("video-playing", "17-video-playing.jpg"), ("video-seek", "18-video-controls-seek.jpg")]:
        rows[state] = compare(args.archive / "screenshots" / original, args.frames / (state + ".png"),
                              args.android_framebuffer)
    print(json.dumps({"apk_sha256": digest(args.apk), "landscape_viewport_pt": [874, 402],
                      "capture_transcript_sha256": digest(args.frames / "media-frames.txt"),
                      "native_seek_ms": list(map(int, timing.groups())), "position_tolerance_pt": 4,
                      "minimum_correlation": .55, "states": rows}, indent=2))


if __name__ == "__main__":
    main()
