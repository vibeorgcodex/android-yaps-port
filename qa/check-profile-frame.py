#!/usr/bin/env python3
"""Compare the Android window's presented profile frame to the 402×874 pt iPhone reference."""
import argparse
import hashlib
import importlib.util
import json
from pathlib import Path

import numpy as np
from PIL import Image


def module(name):
    path = Path(__file__).with_name(name + ".py")
    spec = importlib.util.spec_from_file_location(name, path)
    imported = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(imported)
    return imported


frames = module("compare-ios-android")
tracking = module("check-visual-transitions")
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--ios", required=True, type=Path)
parser.add_argument("--android", required=True, type=Path)
parser.add_argument("--apk", required=True, type=Path)
parser.add_argument("--output", required=True, type=Path)
args = parser.parse_args()

def decode(path):
    image, info = frames.read_frame(path)
    if abs(image.width / image.height - 402 / 874) > .002:
        raise ValueError(f"Expected an uncropped portrait window: {image.size}")
    return image.convert("RGB").resize((402, 874), Image.Resampling.LANCZOS), info


ios, ios_info = decode(args.ios)
android, android_info = decode(args.android)
reference, candidate = tracking.edges(ios), tracking.edges(android)
# Registered regions in screenshot 12-profile-top.jpg from the iPhone recording.
regions = {
    "profile_back": (27, 71, 44, 93), "hero_avatar": (171, 96, 234, 159),
    "family_plus_top": (293, 288, 317, 314), "family_plus_left": (258, 353, 282, 379),
    "family_plus_right": (328, 353, 352, 379), "quality_value": (28, 466, 116, 487),
    "progress_badge": (295, 576, 315, 595),
}
controls = {}
for key, box in regions.items():
    measured = tracking.locate(reference, candidate, box, radius=13)
    controls[key] = {"roi_pt": box, **measured, "within_4pt": tracking.passes(measured, 4)}

# Left and right edges avoid status icons, floating hero parts, and widget copy.
boxes = [(1, 3, 14, 62), (385, 3, 400, 62), (1, 115, 12, 212), (390, 115, 401, 212)]
ref_samples = np.concatenate([np.array(ios.crop(b)).reshape(-1, 3) for b in boxes])
app_samples = np.concatenate([np.array(android.crop(b)).reshape(-1, 3) for b in boxes])
differences = np.abs(ref_samples.astype(float) - app_samples.astype(float))
# Measure the foreground/background luminance separation of the family "＋" and
# the first menu chevron. A white source icon drawn with SRC_ATOP looks correctly
# positioned but much brighter than the translucent glyph in the reference.
def glyph_contrast(frame, box):
    patch = np.asarray(frame.crop(box), dtype=float)
    luma = patch @ np.array([.2126, .7152, .0722])
    return round(float(np.percentile(luma, 98) - np.median(luma)), 2)


glyphs = {}
for key, box in {"family_plus": (292, 288, 318, 314), "menu_chevron": (354, 655, 373, 680)}.items():
    ios_contrast = glyph_contrast(ios, box)
    app_contrast = glyph_contrast(android, box)
    glyphs[key] = {"roi_pt": box, "ios_contrast_of_255": ios_contrast, "android_contrast_of_255": app_contrast,
                   "absolute_error": round(abs(ios_contrast - app_contrast), 2)}
report = {
    "android_apk_sha256": hashlib.sha256(args.apk.read_bytes()).hexdigest(),
    "ios": ios_info, "android": android_info, "viewport_dp": [402, 874],
    "glyph_contrast": glyphs, "controls": controls, "within_4pt": sum(v["within_4pt"] for v in controls.values()),
    "sampled_glow_regions_pt": boxes, "glow_rgb_mae_of_255": round(float(differences.mean()), 2),
    "ios_glow_rgb_mean": np.mean(ref_samples, axis=0).round(2).tolist(),
    "android_glow_rgb_mean": np.mean(app_samples, axis=0).round(2).tolist(),
}
report["limits"] = {"max_anchor_offset_pt": 4, "min_edge_correlation": .55,
                    "max_glow_rgb_mae_of_255": 8, "max_glyph_contrast_error_of_255": 20}
report["pass"] = (report["within_4pt"] == len(controls) and report["glow_rgb_mae_of_255"] <= 8
                  and all(glyph["absolute_error"] <= 20 for glyph in glyphs.values()))
args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
print(f"{report['within_4pt']}/{len(controls)} profile controls within 4 pt; glow RGB MAE {report['glow_rgb_mae_of_255']}/255")
raise SystemExit(0 if report["pass"] else 1)
