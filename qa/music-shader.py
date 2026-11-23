#!/usr/bin/env python3
"""Rebuild or verify the alpha-only atlas used for the iOS micro-shader on Android."""
import argparse
import gzip
import json
from pathlib import Path
import subprocess

import numpy as np
from PIL import Image, ImageDraw, ImageFont

root = Path(__file__).resolve().parents[1]
media = root / "app/src/main/assets/media/ios"
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--write", action="store_true")
parser.add_argument("--apk", type=Path, help="check the shader bytes under the runtime asset name in a built APK")
parser.add_argument("--ios-screen", type=Path, help="iPhone 17 Pro 20-music-for-you-scroll.jpg")
parser.add_argument("--output", type=Path, help="JSON evidence, optionally including iOS glyph scores")
args = parser.parse_args()
raw = subprocess.check_output([
    "ffmpeg", "-v", "error", "-i", str(media / "musicMicroShader.mp4"), "-vf",
    "scale=120:120:flags=area,format=rgb24", "-f", "rawvideo", "-",
])
frames = np.frombuffer(raw, np.uint8).reshape(150, 120, 120, 3)
# This specific HEVC glow is white at varying opacity, composited onto black in H.264.
assert np.max(np.ptp(frames, axis=-1)) <= 2
alpha = frames[:, :, :, 1]
assert np.count_nonzero(np.any(alpha[1:] != alpha[:-1], axis=(1, 2))) == 149
assert np.max(alpha[:, :2, :2]) < 4
atlas = alpha.reshape(10, 15, 120, 120).transpose(0, 2, 1, 3).copy().tobytes()
target = media / "musicMicroShader.frames"
if args.write:
    target.write_bytes(gzip.compress(atlas, compresslevel=9, mtime=0))
saved = np.frombuffer(gzip.decompress(target.read_bytes()), np.uint8)
reference = np.frombuffer(atlas, np.uint8)
error = np.abs(saved.astype(np.int16) - reference.astype(np.int16))
assert error.mean() < 0.5 and error.max() <= 4, "Atlas differs from the decoded movie"
poster = root / "app/src/main/assets/ios_visual/images/musicMicroShaderPoster.png"
first = Image.open(poster).getchannel("A").resize((120, 120), Image.Resampling.BOX)
first_mae = np.abs(alpha[0].astype(np.int16) - np.asarray(first)).mean()
assert first_mae < 2, "Composite does not match the independent iOS poster alpha"
print(f"150 source frames, 5 seconds at 30 fps, transparent corners, first-frame alpha MAE {first_mae:.2f}/255")

report = {"source_frames": len(alpha), "fps": 30, "first_frame_alpha_mae_255": round(float(first_mae), 3)}

wave_video = media / "my-vibe-shader.mp4"
wave = json.loads(subprocess.check_output([
    "ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries",
    "stream=codec_name,width,height,r_frame_rate,nb_frames,duration", "-of", "json", str(wave_video),
], text=True))["streams"][0]
assert wave["codec_name"] == "h264" and (wave["width"], wave["height"]) == (480, 480)
assert wave["r_frame_rate"] == "15/1" and int(wave["nb_frames"]) == 199 and abs(float(wave["duration"]) - 397/30) < 1/15
small = subprocess.check_output(["ffmpeg", "-v", "error", "-threads", "1", "-i", str(wave_video),
                                "-vf", "scale=48:48:flags=area", "-pix_fmt", "rgb24", "-f", "rawvideo", "-"])
sequence = np.frombuffer(small, np.uint8).reshape(199, 48, 48, 3)
wave["distinct_adjacent_frames"] = int(np.any(sequence[1:] != sequence[:-1], axis=(1, 2, 3)).sum())
assert wave["distinct_adjacent_frames"] == 198, "frozen or duplicated wave frames"
report["wave"] = wave


def best_dice(region, glyph):
    height, width = glyph.shape
    mask = region.astype(float)
    kernel = glyph[::-1, ::-1]
    shape = (region.shape[0] + height - 1, region.shape[1] + width - 1)
    overlap = np.fft.irfft2(np.fft.rfft2(mask, s=shape, axes=(0, 1))
                            * np.fft.rfft2(kernel, s=shape, axes=(0, 1)), s=shape, axes=(0, 1))
    overlap = overlap[height-1:region.shape[0], width-1:region.shape[1]]
    integral = np.pad(mask, ((1, 0), (1, 0))).cumsum(axis=0).cumsum(axis=1)
    area = integral[height:, width:] - integral[:-height, width:] - integral[height:, :-width] + integral[:-height, :-width]
    return float((2 * overlap / (area + glyph.sum())).max())


if args.apk:
    import hashlib
    import zipfile
    with zipfile.ZipFile(args.apk) as apk:
        packaged = apk.read("assets/media/ios/" + target.name)
        assert packaged == target.read_bytes(), "Atlas filename/bytes changed during Android packaging"
        assert apk.read("assets/media/ios/" + wave_video.name) == wave_video.read_bytes(), "Packaged wave differs from decoded video"
    report["apk_sha256"] = hashlib.sha256(args.apk.read_bytes()).hexdigest()

if args.ios_screen:
    import hashlib
    # Use the native 3x capture. Shrinking the JPEG first quantises the few-pixel strokes.
    image = Image.open(args.ios_screen).convert("RGB")
    assert image.size == (1206, 2622)
    report["ios_screenshot_sha256"] = hashlib.sha256(args.ios_screen.read_bytes()).hexdigest()
    evidence = {}
    for value, box in {"184": (19, 590, 102, 627), "93": (198, 590, 287, 627)}.items():
        region = np.asarray(image.crop(tuple(3 * point for point in box))).min(axis=2) > 165
        scores = {}
        for path in sorted((root / "app/src/main/assets/ios_visual/fonts").glob("*.ttf")):
            font = ImageFont.truetype(str(path), 96)
            for features in ([], ["pnum"]):
                rendered = Image.new("L", (400, 140))
                ImageDraw.Draw(rendered).text((3, 0), value, font=font, fill=255, features=features)
                glyph = np.asarray(rendered.crop(rendered.getbbox())) > 127
                scores[path.stem + ("_pnum" if features else "")] = round(best_dice(region, glyph), 4)
        evidence[value] = scores
        assert scores["ys_display_bold"] == max(scores.values()) and scores["ys_display_bold"] >= .97
    report["numeral_glyph_dice"] = evidence
    print("iOS numeral Dice", {key: scores["ys_display_bold"] for key, scores in evidence.items()})
if args.output:
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
