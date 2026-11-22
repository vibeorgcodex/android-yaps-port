#!/usr/bin/env python3
"""Reject flat tiles in the ten unobstructed cover positions of the reference collection."""
import argparse
import hashlib
import json
from collections import Counter
from functools import lru_cache
from pathlib import Path

import numpy as np
from PIL import Image, ImageFilter, ImageOps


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


def lettering_signal(tile):
    gray = Image.fromarray(tile).convert("L")
    high_pass = np.asarray(gray, dtype=float) - np.asarray(gray.filter(ImageFilter.GaussianBlur(1.5)))
    return high_pass[15:33, 6:42].ravel()


@lru_cache(maxsize=1)
def coastal_reference():
    assets = Path(__file__).resolve().parents[1] / "app/src/main/assets/ios_visual/collection"
    with Image.open(assets / "Coastal.webp") as source:
        tile = np.asarray(source.convert("RGB").resize((48, 48), Image.Resampling.LANCZOS))
    return tile.astype(float), lettering_signal(tile)


def match_coastal(pixels, nominal_y):
    reference, letters = coastal_reference()
    template_norm = np.linalg.norm(letters)
    best = None
    for y in range(nominal_y - 6, nominal_y + 7):
        for x in range(14, 19):
            tile = pixels[y:y+48, x:x+48]
            signal = lettering_signal(tile)
            strength = np.linalg.norm(signal) / template_norm
            correlation = float(letters @ signal / (template_norm ** 2 * strength)) if strength else 0.0
            color_error = float(np.mean(np.abs(reference[5:43, 5:43] - tile[5:43, 5:43])))
            passed = correlation >= .78 and .5 <= strength <= 2 and color_error <= 6
            result = {"pass": bool(passed), "origin_pt": [x, y], "lettering_correlation": round(correlation, 4),
                      "lettering_strength_ratio": round(float(strength), 4), "mean_rgb_error": round(color_error, 4)}
            if best is None or (passed, correlation) > best[0]:
                best = ((passed, correlation), result)
    return best[1]


def calibrate():
    reference, _ = coastal_reference()
    reference = reference.astype("uint8")
    plain = np.full_like(reference, np.median(reference[5:43, 5:43], axis=(0, 1)))
    with Image.open(Path(__file__).resolve().parents[1] / "app/src/main/assets/ios_visual/collection/Eli.webp") as source:
        other = np.asarray(source.convert("RGB").resize((48, 48), Image.Resampling.LANCZOS))
    wrong_color = np.clip(reference.astype(int) + [-35, -30, -60], 0, 255).astype("uint8")
    cases = {}
    for name, tile, x, intended in (("original", reference, 16, True), ("flat_beige", plain, 16, False),
                                    ("different_album", other, 16, False), ("same_letters_wrong_color", wrong_color, 16, False),
                                    ("original_shifted_12pt", reference, 28, False)):
        canvas = np.full((874, 402, 3), 31, dtype="uint8")
        canvas[596:644, x:x+48] = tile
        measured = match_coastal(canvas, 596)
        cases[name] = {"expected_match": intended, "measured": measured, "pass": measured["pass"] == intended}
    return {"cases": cases, "pass": all(v["pass"] for v in cases.values())}


def seeded_titles(frame, upgraded=False):
    """Match the first four print covers and the two saved films following in-progress movies."""
    observed, _ = registered(frame)
    assets = Path(__file__).resolve().parents[1] / "app/src/main/assets/ios_visual"
    rows = [
        ("movie:yura", 16, 179, "collection/Yura.webp"),
        ("movie:kp-447301", 197, 179, "collection/Inception.webp"),
        ("movie:kp-5283168", 287, 179, "collection/PerfectDays.webp"),
        ("book:gb-E_xrEAAAQBAJ", 16, 378, "collection/Orwell1984.webp"),
        ("book:zamirovskaya-things", 106, 378, "images/mockBookZamirovskaya.jpg"),
        ("book:fedorova-35-july", 197, 378, "images/mockBookFedorova.jpg"),
        ("book:gb-wuiaEAAAQBAJ", 287, 378, "collection/MasterMargarita.webp"),
    ]
    if upgraded:
        rows = [
            ("movie:yura", 16, 179, "collection/Yura.webp"),
            ("movie:kp-5283168", 287, 179, "collection/PerfectDays.webp"),
            ("book:gb-AMoTDgAAQBAJ", 16, 378, "collection/LaPeste.webp"),
            ("book:gb-5UhmEQAAQBAJ", 106, 378, "collection/AnnaKarenina.webp"),
            ("book:gb-wuiaEAAAQBAJ", 197, 378, "collection/MasterMargarita.webp"),
            ("book:gb-mAWwDQAAQBAJ", 287, 378, "collection/Sapiens.webp"),
        ]
    result = {}
    for identity, x, y, image in rows:
        with Image.open(assets / image) as source:
            rendered = np.asarray(ImageOps.fit(source.convert("RGB"), (83, 124), Image.Resampling.LANCZOS),
                                  dtype=np.float32)[6:118, 6:77]
        # A fractional-width tile can round one pixel in either direction across densities.
        errors = []
        for dy in range(-2, 3):
            for dx in range(-2, 3):
                patch = observed[y + 6 + dy:y + 118 + dy, x + 6 + dx:x + 77 + dx]
                errors.append(float(np.abs(rendered - patch).mean()))
        mae = min(errors)
        result[identity] = {"source": image, "rgb_mae": round(mae, 2), "max_rgb_mae": 22, "pass": mae <= 22}
    return result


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
        symbol = type_symbol_iou(pixels, name, boxes[name])
        coastal = match_coastal(pixels, 596 if name == "track-1" else 660) if name.startswith("track-") else None
        if symbol >= .65:
            kind = "type_symbol"
        elif coastal and coastal["pass"]:
            kind = "known_cover"
        else:
            kind = "texture_art" if texture else "blank"
        samples[name] = {"box_pt": boxes[name], "different_fraction": round(fraction, 4),
                         "p95_deviation": round(contrast, 2), "rgb_bins": buckets,
                         "type_symbol_iou": round(symbol, 4),
                         "kind": kind, "pass": kind in ("texture_art", "known_cover") or kind == "type_symbol" and allow_type_icons}
        if coastal:
            samples[name]["coastal_template"] = coastal
    counts = Counter(value["kind"] for value in samples.values())
    return {"frame": frame.name, "frame_sha256": hashlib.sha256(frame.read_bytes()).hexdigest(),
            "compositor_crop_px": crop, "viewport_pt": [402, 874], "samples": samples,
            "counts": {kind: counts[kind] for kind in ("texture_art", "known_cover", "type_symbol", "blank")},
            "artwork": counts["texture_art"] + counts["known_cover"], "allow_type_icons": allow_type_icons,
            "passed": sum(value["pass"] for value in samples.values()), "total": len(samples),
            "pass": all(value["pass"] for value in samples.values())}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("frame", type=Path, nargs="?")
    parser.add_argument("--calibrate-known-cover", action="store_true")
    parser.add_argument("--apk", type=Path, help="record the SHA-256 of the captured APK")
    account = parser.add_mutually_exclusive_group()
    account.add_argument("--upgraded-covers", action="store_true", help="match the preserved older default account order")
    account.add_argument("--seeded-covers", action="store_true", help="verify real initial title artwork by catalog ID")
    parser.add_argument("--allow-type-icons", action="store_true",
                        help="regular offline session: accept the original media-type icon inside its gray tile")
    args = parser.parse_args()
    if args.calibrate_known_cover == bool(args.frame):
        parser.error("provide a frame or --calibrate-known-cover")
    result = calibrate() if args.calibrate_known_cover else inspect(args.frame, args.allow_type_icons)
    if args.seeded_covers or args.upgraded_covers:
        if args.allow_type_icons or not args.frame:
            parser.error("--seeded-covers requires a capture and strict artwork checks")
        result["bound_artwork"] = seeded_titles(args.frame, args.upgraded_covers)
        result["pass"] &= all(row["pass"] for row in result["bound_artwork"].values())
    if args.apk:
        result["apk_sha256"] = hashlib.sha256(args.apk.read_bytes()).hexdigest()
    print(json.dumps(result, indent=2))
    raise SystemExit(int(not result["pass"]))
