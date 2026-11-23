#!/usr/bin/env python3
"""Compare actual audiobook covers in Android screenshots with the signed APK pixels."""

import argparse
import hashlib
import io
import importlib.util
import json
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path
import zipfile

import numpy as np
from PIL import Image, ImageFilter

from apk_artwork import asset_aliases


def require(passed, reason):
    if not passed:
        raise AssertionError(reason)


def read_art(apk, index, edition):
    return apk.read("assets/" + index[edition["image"].removeprefix("asset:")])


def register(picture, artwork):
    # Every hero is horizontally centred. Ignore the rounded corners, search shelf scale and
    # vertical position freely, and score a colour grid inside the physical screen capture.
    with Image.open(picture) as original:
        scale = 180 / original.width
        screen = original.convert("RGB").resize((180, round(original.height * scale)), Image.Resampling.BILINEAR)
    with Image.open(io.BytesIO(artwork)) as source:
        reference = source.convert("RGB").resize((24, 24), Image.Resampling.BILINEAR)
        target = np.asarray(reference, dtype=np.float32)[2:22, 2:22]
    fractions = (np.arange(2, 22) + .5) / 24
    best = (float("inf"), 0, 0)
    filters = {}
    for side in range(40, 178):
        sigma = round((side / 24) * .45, 1)
        if sigma not in filters:
            filters[sigma] = np.asarray(screen.filter(ImageFilter.GaussianBlur(sigma)), dtype=np.float32)
        scene = filters[sigma]
        samples = np.floor(fractions * side).astype(int)
        x = (180 - side) // 2 + samples
        tops = np.arange(max(1, min(round(scene.shape[0] * .56), scene.shape[0] - side + 1)))
        samples_y = tops[:, None] + samples[None, :]
        cells = scene[samples_y[:, :, None], x[None, None, :]]
        errors = np.abs(cells - target).mean(axis=(1, 2, 3)) / 255
        position = int(np.argmin(errors))
        best = min(best, (float(errors[position]), side, position))
    error, side, top = best
    require(error <= .075, f"{picture}: normalized artwork RGB error {error:.3f}")
    return {"frame": picture.name, "normalized_rgb_mae": round(error, 4),
            "cover_bounds_px": [round(((180 - side) / 2) / scale), round(top / scale),
                                round(((180 + side) / 2) / scale), round((top + side) / scale)]}


def capture_player(adb, serial, output, expected_hash, art):
    prefix = [adb, "-s", serial]
    def shell(*command):
        return subprocess.check_output([*prefix, "shell", *command], timeout=45).decode()
    package = "org.vibeorg.yaps"
    installed = shell("pm", "path", package).splitlines()[0].removeprefix("package:").strip()
    require(shell("sha256sum", installed).split()[0] == expected_hash, "capture must use verified APK")
    viewport = tuple(map(int, re.findall(r"(\d+)x(\d+)", shell("wm", "size"))[-1]))
    shell("am", "start", "-W", "-S", "-n", package + "/.MainActivity", "--ei", "qa_tab", "3",
          "--ei", "qa_service_filter", "1", "-f", "0x10008000")
    def hierarchy():
        file = "/sdcard/window-qa-book.xml"
        shell("uiautomator", "dump", file)
        return list(ET.fromstring(shell("cat", file)).iter("node"))
    def until(predicate):
        end = time.monotonic() + 60
        while time.monotonic() < end:
            try:
                found = predicate(hierarchy())
                if found is not None:
                    return found
            except (ET.ParseError, subprocess.SubprocessError):
                pass
            time.sleep(.4)
        raise AssertionError("Timed out waiting for audiobook control")
    button = until(lambda nodes: next((n for n in nodes if n.get("content-desc") == "Слушать"), None))
    bounds = list(map(int, re.findall(r"\d+", button.get("bounds"))))
    shell("input", "tap", str((bounds[0] + bounds[2]) // 2), str((bounds[1] + bounds[3]) // 2))
    spec = importlib.util.spec_from_file_location("registration", Path(__file__).with_name("compare-ios-android.py"))
    registration = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(registration)
    # UiAutomator waits for idle. The actively playing clock can prevent that, so compare the
    # displayed centre cover at player size while it animates in instead of polling UI text.
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        png = subprocess.check_output([*prefix, "exec-out", "screencap", "-p"], timeout=45)
        with Image.open(io.BytesIO(png)) as frame:
            frame.crop(registration.compositor_crop(frame, viewport, None)).resize(viewport, Image.Resampling.LANCZOS).save(output)
        try:
            left, _, right, _ = register(output, art)["cover_bounds_px"]
            if right - left > viewport[0] * .75:
                return
        except AssertionError:
            pass
        time.sleep(.5)
    raise AssertionError("The selected featured audiobook was not displayed at player size")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, required=True)
    parser.add_argument("--frames", type=Path, required=True, help="book-reading screenshots and reference-featured-player.png")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--serial", help="capture the featured audio player on this installed Android device")
    parser.add_argument("--adb", default="adb")
    args = parser.parse_args()
    apk_hash = hashlib.sha256(args.apk.read_bytes()).hexdigest()
    with zipfile.ZipFile(args.apk) as apk:
        catalog = json.loads(apk.read("assets/media/open/catalog.json"))
        print_titles = {r["id"]: r for r in catalog + json.loads(apk.read("assets/discovery.json"))["books"] if r["type"] == "book"}
        audio_titles = {r["id"]: r for r in catalog if r["type"] == "audiobook"}
        index = {}
        aliases = asset_aliases(apk)
        for table in ("open", "poetry"):
            for line in apk.read(f"assets/ios_visual/{table}.tsv").decode().splitlines():
                key, path, _ = line.split("\t")
                logical = "ios_visual/" + path
                index[key] = aliases.get(logical, logical)
        files = {}
        for key, row in audio_titles.items():
            raw = read_art(apk, index, row)
            printed = read_art(apk, index, print_titles[row["relatedId"]])
            require(raw != printed, f"{key}: same print and audiobook artwork")
            with Image.open(io.BytesIO(raw)) as im:
                require(im.width == im.height and im.width > 0, f"{key}: nonsquare or empty audio cover")
                files[key] = {"asset": row["image"], "pixels": im.width, "sha256": hashlib.sha256(raw).hexdigest()}
        require(len({a["sha256"] for a in files.values()}) == len(audio_titles) >= 10, "distinct audiobook artwork")
        comparisons = []
        for profile in ("reference", "compact"):
            for state, key in (("audio-storefront", "open-reading-after-ball"), ("audio-detail", "open-reading-shark"),
                               ("audio", "open-reading-shark")):
                path = args.frames / f"{profile}-book-reading-{state}.png"
                comparisons.append({"catalog_id": key, **register(path, read_art(apk, index, audio_titles[key]))})
        featured = "open-reading-after-ball"
        if args.serial:
            capture_player(args.adb, args.serial, args.frames / "reference-featured-player.png", apk_hash,
                           read_art(apk, index, audio_titles[featured]))
        comparisons.append({"catalog_id": featured, **register(args.frames / "reference-featured-player.png",
                                                               read_art(apk, index, audio_titles[featured]))})
    report = {"apk_sha256": apk_hash, "maximum_rgb_mae": .075,
              "installed_artwork": files, "visual_registrations": comparisons}
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
    print(f"PASS {len(files)} unique square covers and {len(comparisons)} screenshot matches")

if __name__ == "__main__":
    main()
