#!/usr/bin/env python3
"""Reject flat tiles in the ten unobstructed cover positions of the reference collection."""
import argparse
import hashlib
import json
from pathlib import Path

import numpy as np
from PIL import Image


def registered(frame):
    image = Image.open(frame).convert("RGB")
    width, height = image.size
    scale = min(width / 402, height / 874)
    left = (width - 402 * scale) / 2
    top = (height - 874 * scale) / 2
    crop = [round(left), round(top), round(width - left), round(height - top)]
    return np.asarray(image.crop(crop).resize((402, 874), Image.Resampling.LANCZOS)), crop


def type_symbol_iou(pixels, name, box):
    section = name.split("-")[0]
    icon = {"film": "iconTrailerOutline", "book": "iconBook", "track": "iconAlbum"}[section]
    assets = Path(__file__).resolve().parents[1] / "app/src/main/assets/ios_visual/images"
    size = 24 if section == "track" else 32
    left, top, right, bottom = box
    region = pixels[top:bottom, left:right].astype(float)
    # Only a gray panel bearing the specific centered media icon is a valid fallback.
    if np.mean(np.max(np.abs(region - 31), axis=2) <= 5) < .65:
        return 0.0
    actual = np.max(region, axis=2) > 78
    with Image.open(assets / (icon + ".png")) as image:
        glyph = np.asarray(image.convert("RGBA").getchannel("A").resize(
            (size, size), Image.Resampling.LANCZOS)) > 110
    center_x = 39 if section == "book" else 41 if section == "film" else 24
    x = center_x - (5 if section == "track" else 7) - size // 2
    y = (24 - 6 if section == "track" else 62 - 8) - size // 2
    best = 0.0
    for dx in range(-3, 4):
        for dy in range(-3, 4):
            expected = np.zeros_like(actual)
            expected[y+dy:y+dy+size, x+dx:x+dx+size] = glyph
            union = np.sum(actual | expected)
            overlap = np.sum(actual & expected) / union if union else 0.0
            best = max(best, overlap)
    return float(best)


def inspect(frame, allow_type_icons=False):
    pixels, crop = registered(frame)
    boxes = {}
    for section, y in (("film", 179), ("book", 378)):
        for index, x in enumerate((16, 106, 197, 287), 1):
            boxes[f"{section}-{index}"] = [x + 7, y + 8, x + 72, y + 115]
    for index, y in enumerate((597, 661), 1):
        boxes[f"track-{index}"] = [21, y + 6, 59, y + 42]
    samples = {}
    for name, (left, top, right, bottom) in boxes.items():
        rgb = pixels[top:bottom, left:right].reshape(-1, 3)
        delta = np.abs(rgb - np.median(rgb, axis=0)).max(axis=1)
        fraction = float(np.mean(delta > 10))
        contrast = float(np.percentile(delta, 95))
        buckets = len(np.unique(rgb // 16, axis=0))
        texture = fraction >= .05 and contrast >= 10 and buckets >= 8
        symbol = type_symbol_iou(pixels, name, boxes[name]) if allow_type_icons else 0.0
        samples[name] = {"box_pt": boxes[name], "different_fraction": round(fraction, 4),
                         "p95_deviation": round(contrast, 2), "rgb_bins": buckets,
                         "type_symbol_iou": round(symbol, 4),
                         "kind": "type_symbol" if symbol >= .65 else "artwork" if texture else "empty",
                         "pass": texture or symbol >= .65}
    return {"frame": frame.name, "frame_sha256": hashlib.sha256(frame.read_bytes()).hexdigest(),
            "compositor_crop_px": crop, "viewport_pt": [402, 874], "samples": samples,
            "passed": sum(value["pass"] for value in samples.values()), "total": len(samples),
            "pass": all(value["pass"] for value in samples.values())}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("frame", type=Path)
    parser.add_argument("--apk", type=Path, help="record the SHA-256 of the captured APK")
    parser.add_argument("--allow-type-icons", action="store_true",
                        help="regular offline session: accept the original media-type icon inside its gray tile")
    args = parser.parse_args()
    result = inspect(args.frame, args.allow_type_icons)
    if args.apk:
        result["apk_sha256"] = hashlib.sha256(args.apk.read_bytes()).hexdigest()
    print(json.dumps(result, indent=2))
    raise SystemExit(int(not result["pass"]))
