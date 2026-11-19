#!/usr/bin/env python3
"""Verify bundled artwork and, with a reference checkout, preservation of source files."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET

from PIL import Image


def digest(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").digest()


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


def check(reference):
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
            assert digest(movie) == digest(app / "assets/media/ios" / movie.name), f"video changed: {movie.name}"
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


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("reference", type=Path, nargs="?")
    check(parser.parse_args().reference)
