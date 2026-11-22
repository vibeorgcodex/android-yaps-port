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


def track_chevron_gap(frame, first_cover_y):
    # In the iPhone frame the left edge of «Треки» is x=68. Register the vertical
    # band to the first track cover so changes in the preceding shelf heights are independent.
    band = np.asarray(frame.convert("L"))[first_cover_y - 56:first_cover_y - 30]
    letters = np.flatnonzero((band[:, 68:141] > 175).any(axis=0))
    if not len(letters):
        return None
    last_letter_x = int(68 + letters[-1])
    search_x = last_letter_x + 3
    arrow = np.flatnonzero((band[:, search_x:] > 48).sum(axis=0) >= 2)
    if not len(arrow):
        return None
    first_arrow_x = int(search_x + arrow[0])
    return {"last_letter_x_pt": last_letter_x, "first_chevron_x_pt": first_arrow_x,
            "gap_pt": first_arrow_x - last_letter_x}


def track_heading_check(frame, first_cover_y):
    # 11 pt between the final bright ink of «Треки» and the chevron in the archive.
    reference_gap, tolerance = 11, 4
    android = track_chevron_gap(frame, first_cover_y)
    return {"ios_reference_gap_pt": reference_gap, "tolerance_pt": tolerance, "android": android,
            "pass": android is not None and abs(android["gap_pt"] - reference_gap) <= tolerance}


def tile_frames(frame, geometry_file=None):
    """Use the observed native tile widths/stride and y coordinates from this capture."""
    path = geometry_file or frame.with_name("android-geometry.json")
    if geometry_file and not path.is_file():
        raise FileNotFoundError(path)
    if path.exists():
        geometry = json.loads(path.read_text())
        views = geometry["screens"]["collection"]["views_px"]
        if "collection_first_movie_cover" in views:
            sx, sy = 402 / geometry["width_px"], 874 / geometry["height_px"]
            def rect(key):
                x, y, r, b = views[key]["bounds"]
                return [round(x*sx), round(y*sy), round(r*sx), round(b*sy)]
            tiles = {}
            for spec, section in (("movie", "film"), ("book", "book")):
                first = rect(f"collection_first_{spec}_cover")
                second = rect(f"collection_second_{spec}_cover")
                stride = second[0] - first[0]
                if first[2] <= first[0] or first[3] <= first[1] or stride < first[2] - first[0]:
                    raise ValueError(f"Invalid native {spec} bounds: {first}, {second}")
                for index in range(4):
                    shift = index * stride
                    tiles[f"{section}-{index+1}"] = [first[0]+shift, first[1], first[2]+shift, first[3]]
            for n, ordinal in enumerate(("first", "second"), 1):
                tiles[f"track-{n}"] = rect(f"collection_{ordinal}_track_cover")
            if any(x < 0 or r > 402 or y < 0 or b > 874 for x, y, r, b in tiles.values()):
                raise ValueError("Cover verification requires all ten observed tiles to fit the viewport")
            return tiles, "native hierarchy", geometry.get("apk_sha256")
        if geometry_file:
            raise ValueError(f"Native collection cover positions are missing from {path}")
    # Coordinates retained for archives made before the cover IDs were introduced.
    tiles = {f"{kind}-{i}": [x, y, x+83, y+124]
             for kind, y in (("film", 179), ("book", 378))
             for i, x in enumerate((16, 106, 197, 287), 1)}
    tiles.update({"track-1": [16, 597, 64, 645], "track-2": [16, 661, 64, 709]})
    return tiles, "legacy 402x874 reference", None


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


def match_coastal(pixels, nominal_y, nominal_x=16):
    reference, letters = coastal_reference()
    template_norm = np.linalg.norm(letters)
    best = None
    for y in range(nominal_y - 6, nominal_y + 7):
        for x in range(nominal_x - 2, nominal_x + 3):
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


def seeded_titles(frame, tiles, upgraded=False):
    """Match the first four print covers and the two saved films following in-progress movies."""
    observed, _ = registered(frame)
    assets = Path(__file__).resolve().parents[1] / "app/src/main/assets/ios_visual"
    rows = [
        ("movie:yura", "film-1", "collection/Yura.webp"),
        ("movie:kp-447301", "film-3", "collection/Inception.webp"),
        ("movie:kp-5283168", "film-4", "collection/PerfectDays.webp"),
        ("book:gb-E_xrEAAAQBAJ", "book-1", "collection/Orwell1984.webp"),
        ("book:zamirovskaya-things", "book-2", "images/mockBookZamirovskaya.jpg"),
        ("book:fedorova-35-july", "book-3", "images/mockBookFedorova.jpg"),
        ("book:gb-wuiaEAAAQBAJ", "book-4", "collection/MasterMargarita.webp"),
    ]
    if upgraded:
        rows = [
            ("movie:yura", "film-1", "collection/Yura.webp"),
            ("movie:kp-5283168", "film-4", "collection/PerfectDays.webp"),
            ("book:gb-AMoTDgAAQBAJ", "book-1", "collection/LaPeste.webp"),
            ("book:gb-5UhmEQAAQBAJ", "book-2", "collection/AnnaKarenina.webp"),
            ("book:gb-wuiaEAAAQBAJ", "book-3", "collection/MasterMargarita.webp"),
            ("book:gb-mAWwDQAAQBAJ", "book-4", "collection/Sapiens.webp"),
        ]
    result = {}
    for identity, key, image in rows:
        x, y, right, bottom = tiles[key]
        with Image.open(assets / image) as source:
            rendered = np.asarray(ImageOps.fit(source.convert("RGB"), (right-x, bottom-y), Image.Resampling.LANCZOS),
                                  dtype=np.float32)[6:-6, 6:-6]
        # A fractional-width tile can round one pixel in either direction across densities.
        errors = []
        for dy in range(-2, 3):
            for dx in range(-2, 3):
                patch = observed[y + 6 + dy:bottom - 6 + dy, x + 6 + dx:right - 6 + dx]
                errors.append(float(np.abs(rendered - patch).mean()))
        mae = min(errors)
        result[identity] = {"source": image, "rgb_mae": round(mae, 2), "max_rgb_mae": 22, "pass": mae <= 22}
    return result


def inspect(frame, tiles, allow_type_icons=False, check_heading=False):
    pixels, crop = registered(frame)
    boxes = {}
    for key, (x, y, right, bottom) in tiles.items():
        if key.startswith("track-"):
            boxes[key] = [x + 5, y + 6, right - 5, bottom - 6]
        else:
            boxes[key] = [x + 7, y + 8, right - 11, bottom - 9]
    samples = {}
    for name, (left, top, right, bottom) in boxes.items():
        rgb = pixels[top:bottom, left:right].reshape(-1, 3)
        delta = np.abs(rgb - np.median(rgb, axis=0)).max(axis=1)
        fraction = float(np.mean(delta > 10))
        contrast = float(np.percentile(delta, 95))
        buckets = len(np.unique(rgb // 16, axis=0))
        texture = fraction >= .05 and contrast >= 10 and buckets >= 8
        symbol = type_symbol_iou(pixels, name, boxes[name])
        coastal = match_coastal(pixels, tiles[name][1] - 1, tiles[name][0]) if name.startswith("track-") else None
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
    report = {"frame": frame.name, "frame_sha256": hashlib.sha256(frame.read_bytes()).hexdigest(),
            "compositor_crop_px": crop, "viewport_pt": [402, 874], "samples": samples,
            "counts": {kind: counts[kind] for kind in ("texture_art", "known_cover", "type_symbol", "blank")},
            "artwork": counts["texture_art"] + counts["known_cover"], "allow_type_icons": allow_type_icons,
            "passed": sum(value["pass"] for value in samples.values()), "total": len(samples),
            "pass": all(value["pass"] for value in samples.values())}

    if check_heading:
        report["tracks_heading_chevron"] = track_heading_check(Image.fromarray(pixels.astype(np.uint8)), tiles["track-1"][1])
        report["pass"] &= report["tracks_heading_chevron"]["pass"]
    return report


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("frame", type=Path, nargs="?")
    parser.add_argument("--geometry", type=Path, help="native android-geometry.json from this capture")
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
    if args.calibrate_known_cover:
        result = calibrate()
    else:
        tiles, positions, measured_apk = tile_frames(args.frame, args.geometry)
        result = inspect(args.frame, tiles, args.allow_type_icons, check_heading=positions == "native hierarchy")
        result["tile_positions"] = positions
        if measured_apk and args.apk and measured_apk != hashlib.sha256(args.apk.read_bytes()).hexdigest():
            raise ValueError("Geometry report is from a different installed APK")
    if args.seeded_covers or args.upgraded_covers:
        if args.allow_type_icons or not args.frame:
            parser.error("--seeded-covers requires a capture and strict artwork checks")
        result["bound_artwork"] = seeded_titles(args.frame, tiles, args.upgraded_covers)
        result["pass"] &= all(row["pass"] for row in result["bound_artwork"].values())
    if args.apk:
        result["apk_sha256"] = hashlib.sha256(args.apk.read_bytes()).hexdigest()
    print(json.dumps(result, indent=2))
    raise SystemExit(int(not result["pass"]))
