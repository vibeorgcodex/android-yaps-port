#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

toolchain="${YAPS_ANDROID_TOOLCHAIN:-$PWD/.android/toolchain}"
if [[ -z "${YAPS_ANDROID_TOOLCHAIN:-}" && ! -r "$toolchain/sdk/platforms/android-36/android.jar" && -r /workspace/.android-yaps-toolchain/sdk/platforms/android-36/android.jar ]]; then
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
jsoup=app/libs/jsoup-1.18.3.jar
# JVM runtime of Android's org.json (Apache 2.0). The SDK android.jar contains stubs.
# https://repo.maven.apache.org/maven2/com/vaadin/external/google/android-json/0.0.20131108.vaadin1/
android_json=qa/lib/android-json-0.0.20131108.vaadin1.jar
echo "dfb7bae2f404cfe0b72b4d23944698cb716b7665171812a0a4d0f5926c0fac79  $android_json" | sha256sum --check --status
runtime="$android_json:$platform:$jsoup:$build_dir"
# Host checks exercise catalog logic without linking Android-generated resources.
cat > "$build_dir/R.java" <<'JAVA'
package org.vibeorg.yaps;
final class R {
    static final class bool { static final int personal_profile = 1; }
    static final class string {
        static final int poiskkino_search_token = 2;
        static final int google_books_build_key = 3;
    }
}
JAVA
"$javac" --release 11 -cp "$platform:$jsoup" -d "$build_dir" \
    "$build_dir/R.java" app/src/main/java/org/vibeorg/yaps/{Catalog,PersonalPresentation,PersonalCatalog,PersonalStorefront,PublicBookShowcase,CinemaRequests,CinemaFeed,DiscoveryCatalog,DiscoveryShelves,PublicStorefront,BookVersions,KinopoiskImport,KinopoiskProfileVotes,SearchRecents,SearchResults,IosContentLayout}.java qa/CatalogLogicCheck.java qa/SearchResultsCheck.java qa/CinemaRequestsCheck.java qa/PersonalStorefrontCheck.java
"$java" -cp "$runtime" org.vibeorg.yaps.CatalogLogicCheck
"$java" -cp "$runtime" org.vibeorg.yaps.SearchResultsCheck
"$java" -cp "$runtime" org.vibeorg.yaps.CinemaRequestsCheck
"$java" -cp "$runtime" org.vibeorg.yaps.PersonalStorefrontCheck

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

python3 - <<'PY'
import csv
import hashlib
import json
from pathlib import Path

assets = Path("app/src/main/assets")
data = json.loads((assets / "discovery.json").read_text())
books = {row["id"]: row for row in csv.DictReader(Path("qa/demo-edition-art.tsv").open(), delimiter="\t")}
art = {key: assets / "ios_visual" / path for table in (assets / "ios_visual").glob("*.tsv")
       for key, path, density in (row.split("\t") for row in table.read_text().splitlines() if row)}
covers = set()
for row in books.values():
    actual = hashlib.sha256(art[row["art_key"]].read_bytes()).hexdigest()
    assert actual == row["asset_sha256"] and actual not in covers and row["author"], row
    covers.add(actual)
film_art = {row['id'] for row in csv.DictReader(Path('qa/film-art-sources.tsv').open(), delimiter='\t')}
titles = (json.loads((assets / 'catalog.json').read_text())['items'] + data['editions'] + data['movies']
          + data['books'] + json.loads((assets / 'media/open/catalog.json').read_text()))
index = {row['type'] + ':' + row['id']: row for row in titles}
for shelf in data['shelves']:
    if shelf.get('featured') and shelf['tab'] == 3:
        assert not {'book:fedorova-35-july', 'book:graeber-truth'}.intersection(shelf['items'])
    assert len(shelf['items']) == len(set(shelf['items'])) >= 5 and shelf['source'].startswith('https://')
    assert len({index[key]['title'].casefold().replace('ё', 'е') for key in shelf['items']}) == len(shelf['items']), shelf['title']
    assert len({index[key]['type'] for key in shelf['items']}) == 1, shelf['title']
    for key in shelf['items']:
        item = index[key]
        if shelf['tab'] == 3:
            if item['id'] in books:
                proof = books[item['id']]
                assert (item['title'], item['subtitle']) == (proof['title'], proof['author'])
            else:
                assert item['image'].startswith('asset:') and art[item['image'][6:]].is_file(), item
                assert item.get('source', '').startswith('https://'), item['id']
            assert item['id'] not in {'fedorova-35-july', 'graeber-truth'}
            if item['type'] == 'audiobook':
                assert item['duration'] >= 30 and (assets / item['media'][9:]).is_file(), item['id']
        else:
            assert item['id'] in film_art or item['id'] in {'kp-258687', 'kp-447301', 'local-shelf-project', 'kp-4540126', 'kp-5283168'}
lion_books = [row for row in data['editions'] if row.get('isbn') in {'9781484751114', '9781484749500'}]
assert len(lion_books) == 2 and len({row['image'] for row in lion_books}) == 2
open_art = {row.split('\t')[0]: row.split('\t')[1] for row in (assets/'ios_visual/open.tsv').read_text().splitlines()}
for row in lion_books:
    assert row['altTitle'].startswith('Король Лев') and row['subtitle'] == 'Disney Book Group'
    assert row['source'].endswith('package.opf') and row['coverSource'].endswith('images/001.jpg')
    assert (assets/'ios_visual'/open_art[row['image'][6:]]).is_file()
originals = [i for i in data['editions'] if i.get('publisher') == 'Standard Ebooks']
assert len(originals) == 5 and len({i['subtitle'] for i in originals}) == 5
for book in originals:
    words = (assets / 'media/open/books' / (book['id']+'.txt')).read_bytes()
    assert hashlib.sha256(words).hexdigest() == book['textSha256'] and len(words.decode().split()) >= 25_000
    assert book['textParts'] >= 10 and book['language'].startswith('en') and book['altTitle']
    assert book['coverSource'].endswith('/src/epub/images/cover.svg') and 'английском' in book['description']
print('Full English originals:', len(originals), 'with attributed publisher covers and verified complete local texts')
assert index['movie:kp-2360']['description'].startswith('После гибели')
assert all(row['description'].strip() for row in data['editions'] if row['type'] in {'movie','series'})
album = index['album:ost-lion-king-2019']
assert album['altTitle'] == 'Король Лев' and album['releaseYear'] == 2019 and album['subtitle'] == 'Разные исполнители'
assert album['coverSource'].endswith('/img/photos/music.jpg') and (assets/'ios_visual'/open_art[album['image'][6:]]).is_file()
snippet = (assets/'media/open/books/excerpt-anna-karenina.txt').read_text()
assert len(snippet.split()) == 711 and 'Все счастливые семьи похожи' in snippet and snippet.rstrip().endswith('не находил ответа.')
jar = Path('app/libs/jsoup-1.18.3.jar')
assert hashlib.sha256(jar.read_bytes()).hexdigest() == '5be1ccd3228ae5fd6eed1bd6d827bac2bc65b91c20e9957d16ea65f739f15302'
print(f"Signed-out showcase integrity: {len(data['shelves'])} themed/featured shelf definitions, "
      f"{len(books)} identified book editions, {len(covers)} distinct packaged covers; book excerpt 711 words.")
PY
