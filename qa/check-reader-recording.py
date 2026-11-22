#!/usr/bin/env python3
"""Compare settled reader controls with stationary intervals independently identified in the iOS movie."""
import argparse
import hashlib
import importlib.util
import json
from pathlib import Path
import subprocess

import numpy as np
from PIL import Image

spec = importlib.util.spec_from_file_location("transitions", Path(__file__).with_name("check-visual-transitions.py"))
transitions = importlib.util.module_from_spec(spec)
spec.loader.exec_module(transitions)


def text_sample(frame, box):
    return np.asarray(frame.crop(box).resize((100, 135), Image.Resampling.BICUBIC), dtype=np.int16)


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("archive", type=Path)
    cli.add_argument("--android", type=Path, required=True)
    cli.add_argument("--apk", type=Path, required=True)
    cli.add_argument("--anchors", nargs="+", choices=tuple(transitions.CASES["reader"][3]),
                     help="limit the measurement to the named controls (default: all)")
    cli.add_argument("--android-framebuffer", type=int, nargs=2, required=True)
    args = cli.parse_args()
    if min(args.android_framebuffer) < 1:
        cli.error("positive framebuffer dimensions required")
    movie = args.archive / "videos" / transitions.RECORDINGS["reader"]
    names, body, _, anchors = transitions.CASES["reader"]
    if args.anchors:
        anchors = {name: anchors[name] for name in args.anchors}
    pictures = [args.archive / "screenshots" / (name + ".jpg") for name in names]
    captures = [args.android / name for name in ("reader-before.png", "reader-after.png")]
    ios = [transitions.normalized(path) for path in pictures]
    registration = {}
    android = [transitions.normalized(path, transitions.VIEWPORT, args.android_framebuffer, registration)
               for path in captures]
    origin = transitions.edges(ios[0])
    samples = [text_sample(frame, body) for frame in ios]
    sequences = [[], []]
    runs = [0, 0]
    best_frames = [None, None]
    cmd = ["ffmpeg", "-v", "error", "-threads", "1", "-i", str(movie), "-vf", "fps=30,scale=402:874:flags=lanczos",
           "-an", "-pix_fmt", "rgb24", "-f", "rawvideo", "-"]
    total = 0
    frame_bytes = 402 * 874 * 3
    with subprocess.Popen(cmd, stdout=subprocess.PIPE) as decoder:
        while raw := decoder.stdout.read(frame_bytes):
            if len(raw) != frame_bytes:
                raise ValueError("incomplete decoded frame")
            frame = Image.frombytes("RGB", transitions.VIEWPORT, raw)
            feature = transitions.edges(frame)
            sample = text_sample(frame, body)
            matches = [transitions.locate(origin, feature, box) for box in anchors.values()]
            stationary = all(m["dx_pt"] == m["dy_pt"] == 0 and m["correlation"] >= .9 for m in matches)
            for phase in range(2):
                visible = stationary and np.abs(sample - samples[phase]).mean() <= 8
                if visible:
                    if runs[phase] == 0:
                        sequences[phase].append([total, total])
                    sequences[phase][-1][1] = total
                    runs[phase] += 1
                    # Preserve the longest stationary interval and the last frame of that interval.
                    if runs[phase] >= 4 and (best_frames[phase] is None or runs[phase] >= best_frames[phase][0]):
                        best_frames[phase] = (runs[phase], total, feature)
                else:
                    runs[phase] = 0
            total += 1
        if decoder.wait() != 0:
            raise ValueError("movie decoding failed")
    result = {"source_sha256": {p.name: hashlib.sha256(p.read_bytes()).hexdigest()
                                for p in [movie, *pictures, *captures, args.apk]},
              "android_registration": registration, "sampling_fps": 30, "decoded_frames": total,
              "stationary_rule": {"max_text_mae": 8, "max_displacement_pt": 0, "min_anchor_correlation": .9,
                                  "min_consecutive_frames": 4}, "phases": {}}
    for phase, label in enumerate(("before_scroll", "after_scroll")):
        row = {"stationary_intervals_inclusive": [span for span in sequences[phase] if span[1] - span[0] >= 3],
               "pass": False}
        if best_frames[phase] is not None:
            _, index, feature = best_frames[phase]
            candidate = transitions.edges(android[phase])
            matches = {name: transitions.locate(feature, candidate, box) for name, box in anchors.items()}
            row.update({"ios_frame_index": index, "ios_time_s": round(index / 30, 4), "ios_to_android": matches,
                        "pass": all(transitions.passes(match, 4) for match in matches.values())})
        result["phases"][label] = row
    result["pass"] = all(row["pass"] for row in result["phases"].values())
    print(json.dumps(result, indent=2))
    return 0 if result["pass"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
