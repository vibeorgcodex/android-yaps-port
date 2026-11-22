#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

toolchain="${YAPS_ANDROID_TOOLCHAIN:-$PWD/.android/toolchain}"
if [[ ! -d "$toolchain" && -d /workspace/.android-yaps-toolchain ]]; then
    toolchain=/workspace/.android-yaps-toolchain
fi
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$toolchain/sdk}}"
platform="$sdk/platforms/android-36/android.jar"
if [[ ! -r "$platform" ]]; then
    echo 'Android API 36 is required. Set ANDROID_HOME or run scripts/setup-android-linux.sh.' >&2
    exit 1
fi

java_home="${JAVA_HOME:-$toolchain/jdk-21.0.13.1+2}"
if [[ -x "$java_home/bin/javac" ]]; then
    javac="$java_home/bin/javac"
    java="$java_home/bin/java"
else
    javac=javac
    java=java
fi

build_dir="$(mktemp -d)"
trap 'rm -rf "$build_dir"' EXIT
"$javac" --release 11 -cp "$platform" -d "$build_dir" \
    app/src/main/java/org/vibeorg/yaps/{Catalog,CinemaFeed,DiscoveryCatalog,BookVersions,KinopoiskImport,KinopoiskProfileVotes,SearchRecents,IosContentLayout}.java qa/CatalogLogicCheck.java
"$java" -cp "$platform:$build_dir" org.vibeorg.yaps.CatalogLogicCheck

python3 - <<'PY'
import json
from pathlib import Path
from urllib.parse import urlsplit

assets = Path("app/src/main/assets")
data = json.loads((assets / "catalog.json").read_text(encoding="utf-8"))
items = {f"{row['type']}:{row['id']}": row for row in data["items"]}
assert len(items) == len(data["items"]), "Duplicate catalog identity"
assert all(row["title"].strip() for row in items.values()), "Empty catalog title"
assert all(key in items for key in data["collection"]), "Missing collection item"
assert len(data["collection"]) == len(set(data["collection"])), "Duplicate collection item"
assert all(key in items for key in data["children"]), "Missing parent item"
assert all(key in items for group in data["children"].values() for key in group), "Missing child item"
assert all(len(group) == len(set(group)) for group in data["children"].values()), "Duplicate child"
assert data["recents"] == [
    "movie:yura", "track:track-138546809", "book:gb-wuiaEAAAQBAJ", "artist:dz-4505880",
    "movie:fallen-angels", "track:track-5093617", "book:gb-8pCRDwAAQBAJ", "artist:dz-4050205",
], "iOS initial recent order differs"
assert (items["movie:yura"]["position"], items["movie:yura"]["duration"]) == (4230, 5190)
assert (items["movie:fallen-angels"]["position"], items["movie:fallen-angels"]["duration"]) == (2495, 5940)
assert items["track:track-138546809"]["relatedId"] == "14880659", "In Rainbows album relation"
assert len(data["children"]["playlist:own-oldies"]) == 5
assert data["children"]["series:kp-2000461"] == [
    "episode:kp-2000461-s1e1", "episode:kp-2000461-s1e2",
], "White Lotus episode order differs"

visuals = assets / "ios_visual"
images = {key: visuals / path
          for manifest in visuals.glob("*.tsv")
          for key, path, _ in (line.split("\t") for line in manifest.read_text().splitlines() if line)}
for key, row in items.items():
    for field in ["image", "url", "source"]:
        if field in row:
            uri = urlsplit(row[field])
            if field == "image" and uri.scheme == "asset":
                assert uri.path in images and images[uri.path].is_file(), f"Missing local artwork on {key}"
                continue
            assert uri.scheme == "https" and uri.hostname, f"Invalid {field} on {key}"
    if row.get("media", "").startswith("asset:///"):
        path = assets / row["media"].removeprefix("asset:///")
        assert path.is_file() and path.stat().st_size > 0, f"Missing demo media on {key}"

print(f"Catalog seed integrity passed: {len(items)} items, "
      f"{len(data['collection'])} collection entries, {len(data['recents'])} recents, "
      f"{len(data['children'])} child lists")

import hashlib
selection = json.loads((assets / "discovery.json").read_text())
open_media = json.loads((assets / "media/open/catalog.json").read_text())
films = selection["movies"]
assert len(films) == len({x["id"] for x in films}) == 10
assert all(row["url"] == "https://www.kinopoisk.ru/film/" + row["id"][3:] + "/" for row in films)
books = selection["books"] + [row for row in open_media if row["type"] == "book"]
tracks = [row for row in open_media if row["type"] == "track"]
for row in selection["books"]:
    text = (assets / "media/open/books" / (row["id"] + ".txt")).read_bytes()
    assert hashlib.sha256(text).hexdigest() == row["textSha256"], "Proofread text changed: " + row["id"]
    assert row["verifiedWith"] and all(line.rstrip() == line for line in text.decode().splitlines()), row["id"]

assert len({row["id"] for row in books}) >= 10 and len({row["id"] for row in tracks}) >= 10
assert all(row["duration"] >= 30 and (assets / row["media"].removeprefix("asset:///")).is_file() for row in tracks)
indexes = [line.split("\t") for table in ("open.tsv", "poetry.tsv") for line in
           (assets / "ios_visual" / table).read_text().splitlines() if line.strip()]
covers = {row[0]: row[1] for row in indexes}
lengths = []
for book in books:
    words = (assets / "media/open/books" / (book["id"] + ".txt")).read_text().split()
    lengths.append(len(words))
    assert len(words) >= 125 and book["subtitle"].strip() and book["source"].startswith("https://"), book["id"]
    assert (assets / "ios_visual" / covers[book["image"].removeprefix("asset:")]).is_file(), book["id"]
print(f"Discovery integrity passed: {len(films)} films, {len(books)} full texts ({min(lengths)}–{max(lengths)} words), {len(tracks)} tracks")
PY
