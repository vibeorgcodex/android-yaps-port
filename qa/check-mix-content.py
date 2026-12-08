#!/usr/bin/env python3
"""Verify the bundled mix covers and all 30 receipt variants from iOS commit 44c5135."""
import csv
import hashlib
import re
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets/ios_visual"
EXPECTED = {
    "LIKES": "924c6bdbd686e632a8c4388ce4b7b9afd4ab62e68db59a0a1695647ad631ccaa",
    "DISLIKES": "17a30b14b22d6ea3a626ebb17698c1cd46ffa81197445a522ac8bf94bf79dad7",
    "SAVES": "c4dda69972d0f0742bafa46ce0c4af07152d239b8e902897b4c7baa2bbec41eb",
}


def digest(data):
    return hashlib.sha256(data).hexdigest()


def main():
    source = (ROOT / "app/src/main/kotlin/org/vibeorg/yaps/PromoFeedbackCopy.kt").read_text()
    vocabulary = set()
    for key, expected in EXPECTED.items():
        block = re.search(rf"val\s+{key}\s*=\s*arrayOf\((.*?)\n\s*\)", source, flags=re.DOTALL)
        assert block is not None, f"Missing Mix receipt group: {key}"
        phrases = re.findall(r'"([^"]+)"', block.group(1))
        assert len(phrases) == 10 and digest("\n".join(phrases).encode()) == expected, key
        vocabulary.update(phrases)
    assert len(vocabulary) == 30

    manifest = {}
    for key, filename, _ in csv.reader((ASSETS / "home-albums.tsv").read_text().splitlines(), delimiter="\t"):
        manifest[key] = ASSETS / filename
    with (ROOT / "qa/mix-album-art.tsv").open() as records:
        rows = list(csv.DictReader(records, delimiter="\t"))
    assert len(rows) == len(manifest) == 6
    for row in rows:
        path = manifest["homeAlbum" + row["deezer_album_id"]]
        assert digest(path.read_bytes()) == row["packaged_sha256"], row["album"]
        with Image.open(path) as image:
            assert min(image.size) >= 120, (row["album"], image.size)
            image.load()
    print("Mix content passed: 30 original receipts in three groups; 6 additional offline album sleeves verified")


if __name__ == "__main__":
    main()
