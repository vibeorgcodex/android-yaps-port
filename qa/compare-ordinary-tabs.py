#!/usr/bin/env python3
"""Compare ordinary Android navigation captures with the matching user-supplied iOS screenshots."""
import argparse
from datetime import datetime, timezone
import hashlib
import importlib.util
import json
import subprocess
import tempfile
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

HERE = Path(__file__).resolve().parent


def module(name):
    spec = importlib.util.spec_from_file_location(name, HERE / (name + ".py"))
    result = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(result)
    return result


frames = module("compare-ios-android")
motion = module("check-visual-transitions")
collection = module("check-collection-covers")
# Logical coordinates in the supplied 402 × 874 pt iOS portrait frames.
REGIONS = {"header": (0, 62, 402, 118), "body": (0, 118, 402, 714),
           "action_bar": (0, 714, 402, 774), "tab_bar": (0, 782, 402, 844)}
TILES = {"home": 54, "music": 128, "cinema": 201, "books": 274, "collection": 348}


def compare_recordings(root, captures):
    rows = {}
    for state in ("cinema", "books"):
        candidate = captures / (state + ".png")
        if not candidate.exists():
            continue
        names, box, _, _ = motion.CASES[state]
        references = [motion.normalized(root / "screenshots" / (name + ".jpg")) for name in names]
        video = root / "videos" / motion.RECORDINGS[state]
        match = motion.locate_video_frames(video, references, box)
        if not match["pass"]:
            raise ValueError(f"{video.name}: cannot identify the two reference states")
        sample = round(match["matching_states"][0]["time_s"] * 5)
        with tempfile.TemporaryDirectory() as scratch:
            frame = Path(scratch) / "video-frame.png"
            subprocess.run(["ffmpeg", "-loglevel", "error", "-threads", "1", "-i", str(video),
                            "-vf", f"fps=5,select=eq(n\\,{sample}),scale=402:874", "-frames:v", "1",
                            "-threads", "1", str(frame)], check=True)
            metric = frames.compare(frame, candidate, (0, 62, 402, 844), (0, 62, 402, 844), (402, 874),
                                    True, regions=REGIONS)
        rows[state] = {"recording_sha256": hashlib.sha256(video.read_bytes()).hexdigest(), "match": match,
                       "initial_promo_frame": metric}
    return rows


def compare(ref_root, captures, apk, measured):
    if measured.get("home_fixture") != "ordinary" or measured["apk_sha256"] != hashlib.sha256(apk.read_bytes()).hexdigest():
        raise ValueError("The ordinary capture must identify the exact installed APK under test")
    if (measured["width_px"], measured["height_px"], measured["density_dpi"]) != (402, 874, 160):
        raise ValueError("Use the 402 × 874 dp reference profile at density 160")
    samples = {}
    for state, screen in measured["screens"].items():
        if state not in TILES:
            continue
        reference = ref_root / "screenshots" / frames.ARCHIVE_FRAMES[state]
        candidate = captures / (state + ".png")
        if "navigation" not in screen:
            raise ValueError(f"{state}: ordinary touch route missing")
        if not screen.get("views_px") or not candidate.is_file():
            raise ValueError(f"{state}: capture incomplete")
        ios_regions = {name: tuple(3 * coord for coord in box) for name, box in REGIONS.items()}
        pixels = frames.compare(reference, candidate, (0, 186, 1206, 2532), (0, 62, 402, 844),
                                (402, 874), True, regions=ios_regions)
        left = TILES[state] - 15
        anchors = {"tab_glyph": (left, 788, left + 30, 818), "avatar": motion.AVATAR}
        native = screen["geometry"]
        expected_edge = motion.edges(motion.normalized(reference))
        actual_edge = motion.edges(motion.normalized(candidate, (402, 874)))
        localized = {}
        for name, box in anchors.items():
            match = motion.locate(expected_edge, actual_edge, box, radius=12)
            localized[name] = {"reference_box_pt": box, **match, "pass": motion.passes(match, 4)}
        timestamp = datetime.fromtimestamp(candidate.stat().st_mtime, timezone.utc).isoformat(timespec="seconds")
        samples[state] = {"captured_utc": timestamp, "navigation": screen["navigation"], "geometry_checks": len(native),
                          "geometry_failures": {k: v for k, v in native.items() if not v["pass"]},
                          "anchors": localized, "pixels": pixels}
        first_track = screen["views_px"].get("collection_first_track_cover")
        if state == "collection" and first_track:
            ios = collection.track_chevron_gap(motion.normalized(reference), 597)
            check = collection.track_heading_check(motion.normalized(candidate, (402, 874)), first_track["bounds"][1])
            if ios is None or ios["gap_pt"] != check["ios_reference_gap_pt"]:
                raise ValueError("Unexpected iOS reference for the Collection tracks heading")
            samples[state]["tracks_heading_chevron"] = {**check, "ios": ios}
    return {"measured_utc": datetime.now(timezone.utc).isoformat(timespec="seconds"),
            "android_apk_sha256": measured["apk_sha256"], "android_api": measured["sdk"], "viewport_dp": [402, 874], "density_dpi": 160,
            "source_archive": ref_root.name, "os_chrome_masked_pt": {"top": 62, "bottom": 30},
            "anchor_acceptance": {"min_edge_correlation": .55, "max_axis_offset_pt": 4},
            "screens": samples}


def write_pairs(report, reference, captures, directory):
    directory.mkdir(parents=True, exist_ok=True)
    title = ImageFont.truetype("DejaVuSans.ttf", 17)
    detail = ImageFont.truetype("DejaVuSansMono.ttf", 13)
    for state, label in (("home", "Главная"), ("collection", "Коллекция")):
        if state not in report["screens"]:
            continue
        ios = motion.normalized(reference / "screenshots" / frames.ARCHIVE_FRAMES[state])
        android = motion.normalized(captures / (state + ".png"), (402, 874))
        montage = Image.new("RGB", (816, 953), "#191919")
        draw = ImageDraw.Draw(montage)
        draw.text((8, 9), "iOS  ·  " + label, fill="white", font=title)
        draw.text((422, 9), "Android  ·  " + label, fill="white", font=title)
        montage.paste(ios, (0, 36))
        montage.paste(android, (414, 36))
        draw.text((8, 920), "APK SHA-256  " + report["android_apk_sha256"], fill="#e4e4e4", font=detail)
        montage.save(directory / (state + "-comparison.png"))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("reference", type=Path)
    parser.add_argument("captures", type=Path)
    parser.add_argument("--apk", required=True, type=Path)
    parser.add_argument("--recordings", type=Path, help="second iOS archive with cinema and book promo videos")
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--pairs", type=Path, help="write labeled home and collection comparisons here")
    args = parser.parse_args()
    measured = json.loads((args.captures / "android-geometry.json").read_text())
    report = compare(args.reference, args.captures, args.apk, measured)
    if args.recordings:
        report["recorded_promo_frames"] = compare_recordings(args.recordings, args.captures)
    args.output.write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n")
    if args.pairs:
        write_pairs(report, args.reference, args.captures, args.pairs)
    for state, row in report["screens"].items():
        pixels = row["pixels"]
        print(f"{state}: MAE {pixels['mean_absolute_rgb_delta']:.2f}, "
              f"max |Δchannel| ≤16: {pixels['pixels_with_max_channel_delta_at_most_percent']['16']:.2f}%, "
              f"native checks {row['geometry_checks'] - len(row['geometry_failures'])}/{row['geometry_checks']}")


if __name__ == "__main__":
    main()
