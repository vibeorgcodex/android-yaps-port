#!/usr/bin/env python3
"""Check the pixels and provenance of replacement covers, optionally inside the APK."""
import argparse
import csv
import hashlib
import io
import json
import statistics
from pathlib import Path
from zipfile import ZipFile
from apk_artwork import asset_aliases

from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets/ios_visual"


def rows(table):
    with (ROOT / "qa" / table).open(encoding="utf-8") as handle:
        return list(csv.DictReader(handle, delimiter="\t"))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path)
    args = parser.parse_args()
    upgrades = rows("high-resolution-covers.tsv")
    music = rows("music-cover-sources.tsv")
    films = {"cinema/" + r["id"].removeprefix("kp-") + ".webp" for r in rows("film-art-sources.tsv")}
    albums = {"home_albums/" + r["deezer_album_id"] + ".webp" for r in rows("mix-album-art.tsv")}
    entries = {r["asset"] for r in upgrades}
    assert len(entries & films) == 66 and len(entries & albums) == 3 and entries <= films | albums
    ratios = []
    archive = ZipFile(args.apk) if args.apk else None

    aliases = asset_aliases(archive) if archive else {}
    approved = {}
    if aliases:
        record = json.loads((ROOT/"app/stock-artwork/manifest.json").read_text())["items"]
        approved = {r["logical"]:r for r in record}

    def read_asset(name):
        data = (ASSETS / name).read_bytes()
        if archive:
            logical = "ios_visual/"+name
            delivered = archive.read("assets/"+aliases.get(logical,logical))
            if delivered != data:
                row = approved["assets/"+logical]
                assert hashlib.sha256(data).hexdigest() == row["source_sha256"], name
                assert hashlib.sha256(delivered).hexdigest() == row["output_sha256"], name
                with Image.open(io.BytesIO(delivered)) as result, Image.open(io.BytesIO(data)) as source:
                    assert result.size == source.size, name
        return data

    try:
        for row in upgrades + music:
            key = row["asset"]
            data = read_asset(key)
            assert hashlib.sha256(data).hexdigest() == row["packaged_sha256"], key
            with Image.open(io.BytesIO(data)) as img:
                img.load()
                assert img.size == (int(row["width"]), int(row["height"])), key
                if "previous_width" in row:
                    before = (int(row["previous_width"]), int(row["previous_height"]))
                    source = (int(row["source_width"]), int(row["source_height"]))
                    assert all(old < new <= original for old, new, original in zip(before, img.size, source)), key
                    ratios.append((img.width * img.height) / (before[0] * before[1]))
        wave_paths = (ASSETS / "artist-waves.tsv").read_text().splitlines()
        assert len(wave_paths) == 5
        for entry in wave_paths:
            _, path, _ = entry.split("\t")
            with Image.open(io.BytesIO(read_asset(path))) as img:
                assert img.size == (936, 936) and img.mode == "RGBA", path
    finally:
        if archive:
            archive.close()
    print(json.dumps({"posters": len(entries & films), "albums": len(entries & albums),
                      "additional_music_covers": len(music), "station_layers": len(wave_paths),
                      "median_pixel_count_ratio": round(statistics.median(ratios), 3),
                      "apk": args.apk.name if args.apk else None}))


if __name__ == "__main__":
    main()
