#!/usr/bin/env python3
"""Resolve Android artwork keys and local media references inside an actual signed APK."""
import argparse
from collections import Counter
import hashlib
import io
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
from zipfile import ZipFile, ZIP_STORED

from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "app/src/main/assets"
IMAGES = {".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp"}
MEDIA = {".m4a", ".mp4", ".mp3", ".aac", ".ogg", ".webm", ".wav", ".flac", ".amr", ".mkv",
         ".ac3", ".eac3", ".avi", ".ts", ".mpg", ".opus", ".3gp", ".3g2"}
BUNDLED_PORTRAITS = {"artistAquariumPortrait": "portraits/aquarium.png",
                     "artistKanyeWestPortrait": "portraits/kanye-west.webp"}


def safe_path(value):
    path = PurePosixPath(value)
    return bool(value and not path.is_absolute() and ".." not in path.parts and str(path) == value
                and "\\" not in value and "\0" not in value)


def sha256(stream):
    result = hashlib.sha256()
    for block in iter(lambda: stream.read(1024 * 1024), b""):
        result.update(block)
    return result.hexdigest()


def aapt_binary(explicit):
    if explicit:
        return str(explicit)
    available = shutil.which("aapt2")
    if available:
        return available
    sdk_roots = [os.getenv("ANDROID_HOME"), os.getenv("ANDROID_SDK_ROOT"),
                 str(Path(os.environ["YAPS_ANDROID_TOOLCHAIN"]) / "sdk") if os.getenv("YAPS_ANDROID_TOOLCHAIN") else None,
                 "/workspace/.android-yaps-toolchain/sdk"]
    for sdk in filter(None, sdk_roots):
        candidates = sorted(Path(sdk).glob("build-tools/*/aapt2"))
        if candidates:
            return str(candidates[-1])
    raise ValueError("Supply --aapt2 to resolve compiled Android drawable names")


class ApkAudit:
    def __init__(self, archive):
        self.archive = archive
        self.names = set(archive.namelist())
        self.mapping = {}
        self.keys = {}
        self.decoded = set()
        self.checked_local = set()
        self.dimensions = {}
        self.stats = Counter()
        self.private = "assets/personal/catalog.json" in self.names

    def where(self, logical):
        # A private export can contain owner-provided entity and resource names.
        return "private catalog asset" if logical.startswith("personal/") else logical

    def check(self, okay, logical):
        if not okay:
            raise ValueError(f"Unresolved or invalid packaged resource: {self.where(logical)}")

    def table(self, path):
        for line in self.archive.read("assets/" + path).decode("utf-8-sig").splitlines():
            if line.strip() and not line.startswith("#"):
                yield line.split("\t")

    def read_index(self, required):
        name = "stock_artwork.tsv"
        if "assets/" + name in self.names:
            for columns in self.table(name):
                self.check(len(columns) == 2, name)
                original, packed = columns
                self.check(safe_path(original) and safe_path(packed) and original not in self.mapping, name)
                self.check(not original.startswith(("personal/", "public_books/"))
                           and not packed.startswith(("personal/", "public_books/")), name)
                self.mapping[original] = packed
        self.check(not required or bool(self.mapping), name)
        self.stats["mappedFiles"] = len(self.mapping)

    def resolve(self, logical):
        self.check(safe_path(logical), logical)
        path = "assets/" + self.mapping.get(logical, logical)
        self.check(path in self.names, logical)
        return path

    def image(self, logical):
        path = self.resolve(logical)
        self.decode(path, logical)

    def decode(self, path, label):
        if path in self.decoded:
            return
        self.check(path in self.names,label)
        raw = self.archive.read(path)
        try:
            with Image.open(io.BytesIO(raw)) as image:
                image.load()
                self.check(image.width > 0 and image.height > 0, label)
                self.dimensions[path] = image.size
        except (ValueError, OSError) as error:
            raise ValueError(f"Image failed to decode: {self.where(label)}") from error
        self.decoded.add(path)

    def local(self, logical):
        self.stats["localReferences"] += 1
        if logical in self.checked_local:
            return
        self.checked_local.add(logical)
        path = self.resolve(logical)
        suffix = PurePosixPath(logical).suffix.lower()
        if suffix in IMAGES:
            self.image(logical)
        if suffix in MEDIA:
            self.check(self.archive.getinfo(path).compress_type == ZIP_STORED, logical)
        if logical.startswith("personal/assets/"):
            # The owner snapshot addresses original bytes by SHA-256, including art and audio.
            file = PurePosixPath(logical)
            valid = bool(re.fullmatch("[0-9a-f]{64}", file.stem))
            with self.archive.open(path) as stream:
                self.check(valid and sha256(stream) == file.stem, logical)

    def stock(self):
        # Assert logical source paths even for offscreen views or alternate Android variants.
        for source in sorted(SOURCE.rglob("*")):
            if source.is_file():
                logical = source.relative_to(SOURCE).as_posix()
                self.local(logical)
                self.stats["stockSourceFiles"] += 1
        for key, name in BUNDLED_PORTRAITS.items():
            self.keys[key] = "ios_visual/" + name
        for path in sorted(SOURCE.glob("ios_visual/*.tsv")):
            for columns in self.table("ios_visual/" + path.name):
                self.check(len(columns) >= 2, path.name)
                self.keys[columns[0]] = "ios_visual/" + columns[1]
                self.image(self.keys[columns[0]])
                self.stats["artworkIndexRows"] += 1
        for values in self.table("cinema-promo.tsv"):
            self.check(len(values) >= 3, "cinema-promo.tsv")
            for key in values[1:3]:
                if key:
                    self.check(key in self.keys, "cinema-promo.tsv")
                    self.image(self.keys[key])
        for logical in self.mapping:
            self.image(logical)
        leagues = json.loads(self.archive.read("assets/sports/calendar.json")).get("tournaments", {})
        for league in leagues:
            self.image(f"sports/poster-{league}.webp")

    def scan_json(self, node, source):
        if isinstance(node, dict):
            for field, value in node.items():
                if source.startswith("sports/") and field == "image" and isinstance(value, str):
                    self.image("sports/" + value)
                    self.stats["sportsImageReferences"] += 1
                self.scan_json(value, source)
        elif isinstance(node, list):
            for value in node:
                self.scan_json(value, source)
        elif isinstance(node, str):
            if node.startswith("asset:///"):
                self.local(node[len("asset:///"):])
            elif node.startswith("asset:"):
                key = node[len("asset:"):]
                self.check(key in self.keys, source)
                self.image(self.keys[key])
                self.stats["logicalImageReferences"] += 1

    def catalogues(self):
        for name in sorted(self.names):
            if name.startswith("assets/") and name.endswith(".json"):
                self.scan_json(json.loads(self.archive.read(name)), name[len("assets/"):])
                self.stats["catalogues"] += 1

    def packed_manifest(self):
        manifest = json.loads((ROOT / "app/stock-artwork/manifest.json").read_text())
        for row in manifest["items"]:
            logical = row["logical"]
            if not logical.startswith("assets/"):
                continue
            physical = self.resolve(logical[len("assets/"):])
            self.check(physical == row["packaged"], logical)
            self.decode(physical, logical)
            self.check(self.dimensions[physical] == (row["width"], row["height"]), logical)
            with self.archive.open(physical) as stream:
                self.check(sha256(stream) == row["output_sha256"], logical)
            self.stats["verifiedManifestImages"] += 1

    def android_drawables(self, apk, aapt):
        dump = subprocess.check_output([aapt, "dump", "resources", str(apk)], text=True)
        for image in (ROOT / "app/src/main/res/drawable-nodpi").iterdir():
            if image.suffix.lower() not in IMAGES:
                continue
            pattern = (r"(?m)^\s*resource \S+ drawable/" + re.escape(image.stem)
                       + r"\n\s*\(nodpi\) \(file\) (res/[^\s]+)")
            match = re.search(pattern, dump)
            self.check(match, "drawable/" + image.stem)
            self.decode(match[1], "drawable/" + image.stem)
            self.stats["compiledDrawables"] += 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--aapt2", type=Path)
    parser.add_argument("--require-mapping", action="store_true")
    parser.add_argument("--out", type=Path)
    args = parser.parse_args()
    aapt = aapt_binary(args.aapt2)
    with ZipFile(args.apk) as archive:
        audit = ApkAudit(archive)
        audit.read_index(args.require_mapping)
        audit.stock()
        audit.catalogues()
        if args.require_mapping:
            audit.packed_manifest()
        audit.android_drawables(args.apk, aapt)
        with args.apk.open("rb") as apk:
            result = dict(audit.stats, decodedImages=len(audit.decoded), apkSha256=sha256(apk),
                          personal=audit.private, passed=True)
    encoded = json.dumps(result, indent=2, sort_keys=True) + "\n"
    print(encoded, end="")
    if args.out:
        args.out.parent.mkdir(parents=True, exist_ok=True)
        args.out.write_text(encoded)


if __name__ == "__main__":
    main()
