#!/usr/bin/env python3
"""Validate the bundled film hero/transparent wordmark pairs and optionally identify them in Android captures."""
import argparse
import csv
import hashlib
import io
import json
import re
import subprocess
import time
from pathlib import Path

import numpy as np
from PIL import Image, ImageOps


ROOT = Path(__file__).resolve().parents[1] / "app/src/main/assets"
VISUALS = ROOT / "ios_visual"
RESAMPLE = Image.Resampling.BILINEAR


def require(condition, message):
    if not condition:
        raise ValueError(message)


def assets():
    index = {}
    for filename in ("index", "reference", "collection", "home-albums", "films", "promo", "open", "poetry"):
        for key, path, _ in csv.reader((VISUALS / f"{filename}.tsv").read_text().splitlines(), delimiter="\t"):
            index.setdefault(key, VISUALS / path)
    promos, hashes = {}, set()
    for film, scene_key, logo_key, lead in csv.reader((ROOT / "cinema-promo.tsv").read_text().splitlines(), delimiter="\t"):
        require(film not in promos and len(re.findall(r"[А-Яа-яЁё]+", lead)) >= 4, f"{film}: duplicate ID or absent synopsis")
        require(scene_key in index and logo_key in index, f"{film}: artwork missing from Android index")
        with Image.open(index[scene_key]) as img:
            scene = img.convert("RGB")
        with Image.open(index[logo_key]) as img:
            require("A" in img.getbands(), f"{film}: lettering lacks an alpha channel")
            logo = img.convert("RGBA")
        for image, role in ((scene, "scene"), (logo, "lettering")):
            digest = hashlib.sha256(image.tobytes()).digest()
            require(digest not in hashes, f"{film}: reuses another film's {role}")
            hashes.add(digest)
        alpha = np.asarray(logo)[:, :, 3]
        opaque = float((alpha >= 192).mean())
        transparent = float((alpha <= 10).mean())
        ys, xs = np.where(alpha >= 48)
        require(.025 <= opaque <= .88 and transparent >= .08, f"{film}: absent lettering or opaque rectangular backing")
        require((np.ptp(xs) + 1) / logo.width >= .7 and (np.ptp(ys) + 1) / logo.height >= .65,
                f"{film}: excessive blank alpha margins")
        contrast = np.asarray(scene.resize((40, 40), RESAMPLE)).std(axis=(0, 1)).mean()
        require(min(scene.size) >= 120 and min(logo.size) >= 36 and contrast >= 12, f"{film}: empty/low-resolution scene or lettering")
        promos[film] = (scene, logo, {"hero_px": scene.size, "logo_px": logo.size, "ink": round(opaque, 3),
                                     "transparent": round(transparent, 3), "hero_rgb_std": round(float(contrast), 2)})
    require(len(promos) >= 6, "fewer than six complete offline promos")
    for film, (image, _, metrics) in promos.items():
        reference = ImageOps.fit(image, (180, 224), method=RESAMPLE)
        nearest = max((registration(reference, (0, 0, 180, 224), scene), other)
                      for other, (scene, _, _) in promos.items() if film != other)
        require(nearest[0] < .93, f"{film}: hero duplicates {nearest[1]} (r={nearest[0]:.3f})")
        metrics["nearest_other_hero"] = round(nearest[0], 3)
    sources = list(csv.DictReader((ROOT.parents[3] / "qa/cinema-promo-sources.tsv").read_text().splitlines(), delimiter="\t"))
    require({row["id"] for row in sources if row["scene_source"] and row["lettering_source"]} >= promos.keys(),
            "missing hero or lettering source")
    offline = [entry["id"] for entry in json.loads((ROOT / "cinema-shelves.json").read_text())["promo"]]
    require(len(set(offline)) == len(offline) and len(offline) >= 6, "duplicate IDs or insufficient offline slides")
    require(not (set(offline) - promos.keys()), "offline promos without wordmarks: " + ", ".join(sorted(set(offline) - promos.keys())))
    return promos


def registration(image, bounds, reference):
    left, top, right, bottom = bounds
    size = (right - left, bottom - top)
    actual = image.crop(bounds)
    model = ImageOps.fit(reference, size, method=RESAMPLE)
    # Compare the central upper scene, away from the rounded top corners, lettering and bottom fade.
    region = tuple(round(v) for v in (.12 * size[0], .10 * size[1], .88 * size[0], .39 * size[1]))
    def features(frame):
        rgb = np.asarray(frame.crop(region).resize((64, 36), RESAMPLE), dtype=np.float32)
        rgb -= rgb.mean(axis=(0, 1), keepdims=True)
        return rgb
    x, y = features(actual), features(model)
    return float((x * y).sum() / max(1e-6, np.linalg.norm(x) * np.linalg.norm(y)))


def wordmark(image, bounds, scale, reference):
    # Register in dp so the same one-pixel search covers different raster densities.
    frame = image.resize((round(image.width / scale), round(image.height / scale)), RESAMPLE)
    data = np.asarray(frame, dtype=np.int16)
    l, t, r, b = [round(v / scale) for v in bounds]
    factor = min(238 / reference.width, 61.2 / reference.height)
    template = np.asarray(reference.resize((max(1, round(reference.width * factor)),
                                            max(1, round(reference.height * factor))), RESAMPLE))
    mask = template[:, :, 3] >= 184
    yy, xx = np.where(mask)
    ey, ex = np.where(template[:, :, 3] <= 8)
    require(len(xx) >= 15 and len(ex) >= 15, "unusable lettering after Android FIT_CENTER")
    x_center = round((l + r - template.shape[1]) / 2)
    colors = template[yy, xx, :3].astype(np.int16)
    typical = np.median(colors, axis=0)
    best, anchor, coverage, separation = -1, None, 0., 0.
    for x in range(max(0, x_center - 2), min(frame.width - template.shape[1], x_center + 2) + 1):
        for y in range(max(0, t + round((b - t) * .28)), min(frame.height - template.shape[0], b + 16) + 1):
            error = np.abs(data[y + yy, x + xx] - colors).mean(axis=1)
            near = float((error <= 48).mean())
            if near < best:
                continue
            # A white patch behind a white title must not pass as lettering.
            stray = float((np.abs(data[y + ey, x + ex] - typical).mean(axis=1) <= 48).mean())
            contrast = near - stray
            score = near - .20 * max(0, .45 - contrast)
            if score > best:
                best, anchor, coverage, separation = score, (x, y), near, contrast
    return anchor, coverage, separation


def check_frame(promos, image, bounds, density, expected=None, viewport=None, negative_control=False):
    if viewport and tuple(viewport) != image.size:
        width, height = viewport
        scale = min(image.width / width, image.height / height)
        dx, dy = (image.width - width * scale) / 2, (image.height - height * scale) / 2
        # Android already rasterized each logical pixel. Sample its compositor center without
        # applying a second low-pass filter to one-pixel strokes in titles such as Dune.
        image = image.resize((width, height), Image.Resampling.NEAREST,
                             (dx, dy, image.width - dx, image.height - dy))
    require(0 <= bounds[0] < bounds[2] <= image.width and 0 <= bounds[1] < bounds[3] <= image.height,
            "native movie cover falls outside screenshot")
    scores = sorted(((registration(image, bounds, arts[0]), film) for film, arts in promos.items()), reverse=True)
    correlation, film = scores[0]
    require(correlation >= .78 and correlation - scores[1][0] > .12, f"unmatched hero: {scores[:3]}")
    require(expected in (None, film), f"registered {film} instead of {expected}")
    logo = promos[film][1]
    scale = density / 160
    position, coverage, separation = wordmark(image, bounds, scale, logo)
    require(coverage >= .69 and separation >= .30, f"{film}: title image not found, matched ink={coverage:.3f}, separation={separation:.3f}")
    result = {"film": film, "hero_correlation": round(correlation, 4), "runner_up": round(scores[1][0], 4),
              "matched_logo_ink": round(coverage, 4), "ink_separation": round(separation, 4), "logo_origin_dp": position}
    if negative_control:
        factor = min(238 / logo.width, 61.2 / logo.height)
        x, y = position
        box = tuple(round(v * scale) for v in (x - 2, y - 2, x + logo.width * factor + 2, y + logo.height * factor + 2))
        l, t, r, b = box
        erased = image.copy()
        erased.paste(image.crop((l, 2 * t - b, r, t)), box)
        _, false_match, false_separation = wordmark(erased, bounds, scale, logo)
        require(false_match < .69 or false_separation < .30, f"{film}: detector accepted the original scene after erasing its wordmark")
        result["erased_logo_ink"] = round(false_match, 4)
    return result


def capture(promos, adb, serial, package, destination):
    from android_views import parse_views
    prefix = [adb, "-s", serial]
    def shell(*args):
        return subprocess.check_output([*prefix, "shell", *args], timeout=55, text=True)

    destination.mkdir(parents=True, exist_ok=True)
    viewport = tuple(map(int, re.findall(r"(\d+)x(\d+)", shell("wm", "size"))[-1]))
    density = int(re.findall(r"density:\s*(\d+)", shell("wm", "density"))[-1])
    apk_path = shell("pm", "path", package).strip().splitlines()[0].removeprefix("package:")
    signature = shell("sha256sum", apk_path).split()[0]
    shell("am", "start", "-W", "-n", f"{package}/org.vibeorg.yaps.MainActivity", "--ei", "qa_tab", "2",
          "-f", "0x10008000")  # FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_CLEAR_TASK, supported on API 26.
    manifest = {"package": package, "apk_sha256": signature, "serial": serial,
                "viewport": viewport, "density": density, "frames": []}
    seen = set()
    for index in range(6):
        until = time.monotonic() + 65
        last_error = ""
        while time.monotonic() < until:
            time.sleep(.8)
            hierarchy = shell("dumpsys", "activity", "top")
            # Android's application ID can have a flavor suffix; native class names use the base namespace.
            views = parse_views(hierarchy.replace(package, "org.vibeorg.yaps"))
            if "service_movie_cover" not in views or not views.get("tab_cinema", {}).get("selected"):
                last_error = "waiting for selected cinema tab"
                continue
            bounds = views["service_movie_cover"]["bounds"]
            raw = subprocess.check_output([*prefix, "exec-out", "screencap", "-p"], timeout=55)
            with Image.open(io.BytesIO(raw)) as screenshot:
                try:
                    match = check_frame(promos, screenshot.convert("RGB"), bounds, density, viewport=viewport)
                except ValueError as error:
                    last_error = str(error)
                    continue
            if match["film"] in seen:
                last_error = f"showing previously captured slide {match['film']}"
                continue
            filename = f"cinema-{index + 1}-{match['film']}.png"
            (destination / filename).write_bytes(raw)
            seen.add(match["film"])
            manifest["frames"].append({"file": filename, "cover": bounds, "film": match["film"]})
            (destination / "frames.json").write_text(json.dumps(manifest, indent=2, ensure_ascii=False))
            print(f"Captured {match['film']} (hero r={match['hero_correlation']}, wordmark ink={match['matched_logo_ink']})", flush=True)
            break
        else:
            raise ValueError(f"Could not register cinema slide {index + 1}: {last_error}")
        if index < 5:
            left, top, right, bottom = bounds
            y = round(top + .46 * (bottom - top))
            x1, x2 = round(left + .77 * (right - left)), round(left + .23 * (right - left))
            shell("input", "swipe", str(x1), str(y), str(x2), str(y), "520")
    return destination / "frames.json"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group()
    source.add_argument("--captures", type=Path, help="JSON with density and frames [{file, cover:[left,top,right,bottom], film?}].")
    source.add_argument("--device", help="ADB serial of an installed Android reference session. Capture all six slides.")
    parser.add_argument("--directory", type=Path, help="Destination for captured PNGs and their native bounds.")
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--package", default="org.vibeorg.yaps")
    parser.add_argument("--output", type=Path, help="Write the numeric report to this JSON file.")
    args = parser.parse_args()
    promos = assets()
    report = {"assets": {film: arts[2] for film, arts in promos.items()}, "frames": []}
    captures = args.captures
    if args.device:
        if not args.directory:
            parser.error("--device requires --directory")
        captures = capture(promos, args.adb, args.device, args.package, args.directory)
    if captures:
        metadata = json.loads(captures.read_text())
        if "apk_sha256" in metadata:
            report["apk_sha256"] = metadata["apk_sha256"]
        require(metadata["frames"], "no captures")
        if "serial" in metadata:
            require(len(metadata["frames"]) == 6, "device capture must contain all six swiped slides")
        for frame in metadata["frames"]:
            with Image.open(captures.parent / frame["file"]) as picture:
                result = check_frame(promos, picture.convert("RGB"), frame["cover"], metadata["density"],
                                     frame.get("film"), metadata.get("viewport"), negative_control=True)
            digest = hashlib.sha256((captures.parent / frame["file"]).read_bytes()).hexdigest()
            report["frames"].append({"file": frame["file"], "sha256": digest, **result})
        require(len({r["film"] for r in report["frames"]}) == len(report["frames"]), "duplicate captured slide after swipe")
    encoded = json.dumps(report, indent=2, ensure_ascii=False) + "\n"
    if args.output:
        args.output.write_text(encoded)
    print(encoded, end="")


if __name__ == "__main__":
    main()
