#!/usr/bin/env python3
"""Recognize the two Home station actions in a registered 402 × 874 viewport."""
import argparse
import json
from pathlib import Path

import numpy as np
from PIL import Image


ART = Path(__file__).resolve().parents[1] / "app/src/main/assets/ios_visual/images"
GLYPHS = ("promoDislike", "promoLike", "promoSaveMusic", "iconCross", "iconAdd")
CONTROLS = ((254.5, "promoDislike"), (300.5, "promoSaveMusic"))


def silhouettes():
    result = {}
    for name in GLYPHS:
        with Image.open(ART / (name + ".png")) as source:
            alpha = source.convert("RGBA").getchannel("A").resize((60, 60), Image.Resampling.LANCZOS)
        result[name] = np.asarray(alpha) > 127
    return result


def registered_mask(image, center, center_y=263):
    scale = min(image.width / 402, image.height / 874)
    left = (image.width - 402 * scale) / 2
    top = (image.height - 874 * scale) / 2
    bounds = (left + (center - 15) * scale, top + (center_y - 15) * scale,
              left + (center + 15) * scale, top + (center_y + 15) * scale)
    area = image.crop(tuple(round(p) for p in bounds)).resize((90, 90), Image.Resampling.BILINEAR)
    return np.asarray(area.convert("L")) > 134


def best_iou(observed, template):
    maximum = 0
    foreground = int(observed.sum()) + int(template.sum())
    # At 3 source pixels per pt, allow two points plus one sample of registration error.
    for y in range(8, 23):
        for x in range(8, 23):
            overlap = int(np.count_nonzero(observed[y:y + 60, x:x + 60] & template))
            maximum = max(maximum, overlap / (foreground - overlap))
    return maximum


def check(path, templates):
    answers = {}
    controls, center_y = CONTROLS, 263
    geometry = path.parent / "android-geometry.json"
    if geometry.is_file() and path.stem == "home":
        screen = json.loads(geometry.read_text())["screens"].get("home", {})
        if "feedback_face_dp" in screen:
            left, top, right, bottom = screen["feedback_face_dp"]
            if abs(bottom - top - 40) > 1 or right - left < 39:
                raise ValueError(f"Unexpected reaction geometry {screen['feedback_face_dp']}")
            expanded = right - left > 41
            # The dismiss face stays 6dp before the capsule. Its glyph and the positive glyph
            # are both measured in the screenshot, using the control's published Android bounds.
            controls = ((left - 26, "promoDislike"), (left + (26 if expanded else 20), "promoSaveMusic"))
            center_y = (top + bottom) / 2
    with Image.open(path) as image:
        for center, expected in controls:
            observed = registered_mask(image, center, center_y)
            scores = {name: best_iou(observed, template) for name, template in templates.items()}
            detected = max(scores, key=scores.get)
            runner_up = max(value for name, value in scores.items() if name != expected)
            answers[expected] = {
                "detected": detected, "IoU": round(scores[expected], 4),
                "passed": scores[expected] >= .80 and scores[expected] - runner_up >= .18
            }
    return answers


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("frames", nargs="+", type=Path, help="Home at rest, default station save style")
    args = parser.parse_args()
    templates = silhouettes()
    results = {str(frame): check(frame, templates) for frame in args.frames}
    print(json.dumps(results, ensure_ascii=False, indent=2))
    return int(any(not value["passed"] for frame in results.values() for value in frame.values()))


if __name__ == "__main__":
    raise SystemExit(main())
