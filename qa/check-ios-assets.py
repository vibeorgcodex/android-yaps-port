#!/usr/bin/env python3
"""Verify bundled artwork and, with a reference checkout, preservation of source files."""
import argparse
import csv
import hashlib
import io
import json
from pathlib import Path
import re
import subprocess
from zipfile import ZipFile
from apk_artwork import verify_images
import xml.etree.ElementTree as ET

from PIL import Image, ImageChops, ImageStat


def digest(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").digest()


def check_wave(source, android):
    def video(path):
        report = subprocess.check_output(["ffprobe", "-v", "error", "-select_streams", "v:0",
                                          "-show_entries", "stream=codec_name,width,height,r_frame_rate,nb_frames,duration",
                                          "-of", "json", str(path)], text=True)
        return json.loads(report)["streams"][0]

    original, clip = video(source), video(android)
    assert clip["codec_name"] == "h264" and (clip["width"], clip["height"]) == (480, 480), clip
    assert clip["r_frame_rate"] == "15/1" and int(clip["nb_frames"]) == 199, clip
    assert abs(float(original["duration"]) - float(clip["duration"])) < 1 / 15, clip
    output = subprocess.run(["ffmpeg", "-hide_banner", "-threads", "1", "-i", str(source),
                             "-threads", "1", "-i", str(android), "-filter_complex",
                             "[0:v]fps=15,scale=480:480:flags=lanczos,setsar=1[a];[1:v]setsar=1[b];[a][b]ssim",
                             "-an", "-f", "null", "-"], check=True, capture_output=True, text=True)
    score = float(re.search(r"SSIM .*All:([\d.]+)", output.stderr).group(1))
    assert score >= .99, f"wave composition changed: SSIM {score}"
    print(f"Wave: {clip['nb_frames']} frames, {clip['duration']} seconds, SSIM {score:.6f}")


def reference_images(root):
    expected_images = {}
    for asset in (root / "Assets.xcassets").glob("*.imageset"):
        metadata = asset / "Contents.json"
        if not metadata.is_file():
            continue
        images = json.loads(metadata.read_text(encoding="utf-8"))["images"]
        candidates = [(int(row.get("scale", "1x").rstrip("x")), asset / row["filename"])
                      for row in images if "filename" in row and (asset / row["filename"]).is_file()]
        if candidates:
            expected_images[asset.stem] = max(candidates, key=lambda candidate: candidate[0])[1]
    return expected_images


def check_collection_assets(directory, archive):
    provenance = Path(__file__).with_name("collection-cover-sources.tsv")
    with provenance.open(encoding="utf-8") as stream:
        sources = {row["key"]: row for row in csv.DictReader(stream, delimiter="\t")}
    with Path(__file__).with_name("collection-poster-sources.tsv").open(encoding="utf-8") as stream:
        posters = {row["image_key"]: row for row in csv.DictReader(stream, delimiter="\t")}
    with Path(__file__).with_name("music-cover-sources.tsv").open(encoding="utf-8") as stream:
        releases = {row["asset"]: row for row in csv.DictReader(stream, delimiter="\t")}
    index = (directory / "collection.tsv").read_text(encoding="utf-8").splitlines()
    seen, release_keys = set(), set()
    for row in index:
        key, filename, density = row.split("\t")
        assert key not in seen and density == "0", key
        seen.add(key)
        if filename in releases:
            expected_filename = "home_albums/6709163.webp" if key == "collectionSingles8698" else "collection/" + key.removeprefix("collection") + ".webp"
            assert filename == expected_filename and (key in sources or key == "collectionSingles8698"), key
            release = releases[filename]
            assert digest(directory / filename).hex() == release["packaged_sha256"] and release["release"], key
            if release["source"].startswith("https://"):
                assert re.search(r"/blob/[0-9a-f]{40}/", release["source"]), key
            else:
                assert digest(Path(__file__).resolve().parents[1] / release["source"]).hex() == release["source_sha256"], key
            with Image.open(directory / filename) as image:
                assert image.size == (int(release["width"]), int(release["height"])), key
            release_keys.add(key)
            continue
        assert filename.startswith("collection/"), key
        if key in posters:
            poster = posters[key]
            assert re.search(r"/blob/[0-9a-f]{40}/", poster["source"]), key
            assert hashlib.sha256((directory / filename).read_bytes()).hexdigest() == poster["packaged_sha256"], key
            with Image.open(directory / filename) as image:
                assert image.height > image.width >= 100, poster["catalog_id"]
            continue
        source = sources[key]
        bounds = tuple(int(source[field]) for field in ("left", "top", "right", "bottom"))
        with Image.open(directory / filename) as image:
            width, height = image.size
            assert (width, height) == (bounds[2] - bounds[0], bounds[3] - bounds[1]), key
            assert image.mode == "RGBA" and image.getpixel((0, 0))[3] == 0, key
            assert image.getpixel((width // 2, height // 2))[3] == 255, key
            alpha = image.getchannel("A")
            assert alpha.histogram()[255] >= width * height * .90, key
            if archive:
                with Image.open(archive / "screenshots" / source["screenshot"]) as capture:
                    assert capture.size == (1206, 2622), source["screenshot"]
                    expected = capture.convert("RGB").crop(bounds)
                # Compare identically encoded color. An uncompressed JPEG crop retains more
                # chroma detail than 4:2:0 WebP on saturated album covers such as In Rainbows.
                expected.putalpha(alpha)
                encoded = io.BytesIO()
                expected.save(encoded, format="WEBP", quality=96, method=6)
                encoded.seek(0)
                with Image.open(encoded) as reproduced:
                    difference = ImageChops.difference(reproduced.convert("RGB"), image.convert("RGB"))
                mean = ImageStat.Stat(difference, alpha.point(lambda a: 255 if a == 255 else 0)).mean
                assert max(mean) < 2, f"{key} does not match its encoded iOS artwork: {mean}"
    assert seen == set(sources) | set(posters) | release_keys and len(release_keys) == len(releases), "collection indices and provenance differ"
    print(f"Verified {len(posters)} title posters, {len(release_keys)} full release covers and {len(set(sources) - release_keys)} collection artwork crops" + (" against the supplied iOS archive." if archive else "."))


def check(reference, archive):
    app = Path(__file__).resolve().parents[1] / "app/src/main"
    directory = app / "assets/ios_visual"
    source = reference / "PlusProtoApp" if reference else None
    origins = reference_images(source) if source else {}
    keys = set()
    exact = vectors = 0
    for row in (directory / "index.tsv").read_text(encoding="utf-8").splitlines():
        key, filename, density = row.split("\t")
        assert key not in keys, f"duplicate image-set key: {key}"
        keys.add(key)
        target = directory / filename
        with Image.open(target) as image:
            width, height = image.size
            assert width > 0 and height > 0, f"empty image: {filename}"
            image.verify()
        if not source:
            continue

        original = origins[key]
        if original.suffix.lower() == ".svg":
            with Image.open(target) as image:
                assert image.convert("RGBA").getchannel("A").getbbox(), f"empty rasterization: {key}"
            xml = ET.parse(original).getroot()
            lengths = (xml.get("width", ""), xml.get("height", ""))
            if all(re.fullmatch(r"[0-9.]+(?:px)?", length) for length in lengths):
                points = [float(length.removesuffix("px")) for length in lengths]
                assert abs(points[0] * 3 - width) < 1.1 and abs(points[1] * 3 - height) < 1.1, key
            assert int(density) == 480, key
            vectors += 1
        else:
            assert digest(target) == digest(original), f"raster changed: {key}"
            exact += 1
    if source:
        assert keys == origins.keys(), f"image sets differ: {keys ^ origins.keys()}"
        for font in (source / "Fonts").glob("*.ttf"):
            target = directory / "fonts" / font.name.replace(" ", "_").replace("-", "_").lower()
            assert digest(target) == digest(font), f"font changed: {font.name}"
        icon = source / "Assets.xcassets/AppIcon.appiconset/AppIcon.png"
        assert digest(icon) == digest(app / "res/drawable-nodpi/ios_app_icon.png"), "launcher icon changed"
        for movie in (source / "Videos").glob("*.mp4"):
            android = app / "assets/media/ios" / movie.name
            if movie.name == "my-vibe-shader.mp4":
                check_wave(movie, android)
            else:
                assert digest(movie) == digest(android), f"video changed: {movie.name}"
    print(f"Decoded {len(keys)} bundled images."
          + (f" Preserved {exact} source rasters and verified {vectors} SVG exports." if source else ""))
    supplements = directory / "reference.tsv"
    if supplements.is_file():
        crops = 0
        for row in supplements.read_text(encoding="utf-8").splitlines():
            key, filename, density = row.split("\t")
            assert key not in keys and filename.startswith("reference/"), f"invalid supplemental key: {key}"
            keys.add(key)
            with Image.open(directory / filename) as image:
                assert image.mode == "RGBA" and image.width == image.height <= 1062, key
                assert all(pixel == (0, 0, 0, 0) for pixel in (
                    image.getpixel((0, 0)), image.getpixel((image.width - 1, 0)),
                    image.getpixel((0, image.height - 1)), image.getpixel((image.width - 1, image.height - 1)),
                )), f"background at a rounded corner: {key}"
                assert image.getpixel((image.width // 2, image.height // 2))[3] == 255, key
                assert density == "0", key
            crops += 1
        print(f"Decoded and verified {crops} isolated reference cover crops.")
    check_collection_assets(directory, archive)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("reference", type=Path, nargs="?")
    parser.add_argument("--archive", type=Path, help="extracted first iOS design-reference archive")
    parser.add_argument("--apk", type=Path, help="verify delivered derivatives against the stock manifest")
    args = parser.parse_args()
    check(args.reference, args.archive)
    if args.apk:
        with ZipFile(args.apk) as archive:
            print(json.dumps(verify_images(archive),sort_keys=True))
