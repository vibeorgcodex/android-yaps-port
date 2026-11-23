"""Embed an explicitly supplied anonymous Bookmate storefront into a portable APK."""
import json
from pathlib import Path
import re
from urllib.parse import urlsplit

from personal_kinopoisk import distinct_keys

STOCK = "asset:///public_books/covers/"
IMAGE = re.compile(r"[0-9a-f]{64}\.(?:png|jpg|webp)")
ID = re.compile(r"bookmate-[A-Za-z0-9_.-]{1,160}")
TYPES = {"book", "audiobook"}


def expect(condition, reason):
    if not condition:
        raise ValueError("Anonymous book storefront: " + reason)


def text(value):
    return isinstance(value, str) and "\x00" not in value


def strings(value):
    return isinstance(value, list) and all(text(s) for s in value)


def validate(catalog, image):
    expect(isinstance(catalog, dict) and set(catalog) - {"editorial"} == {"schemaVersion", "mode", "language", "coverage", "items", "shelves"}, "invalid catalog fields")
    expect(type(catalog["schemaVersion"]) is int and catalog["schemaVersion"] == 1 and catalog["mode"] == "anonymous" and catalog["language"] == "ru", "expected an anonymous Russian storefront")
    coverage = catalog["coverage"]
    expect(isinstance(coverage, dict) and set(coverage) <= {"complete", "reasons", "finishedAt"}
           and type(coverage.get("complete")) is bool and strings(coverage.get("reasons", []))
           and text(coverage.get("finishedAt", "")), "invalid coverage")
    expect(isinstance(catalog["items"], list) and isinstance(catalog["shelves"], list) and (catalog["shelves"] or catalog.get("editorial")), "missing shelves")
    keys = set()
    fields = {"id", "type", "title", "subtitle", "authors", "readers", "description", "age", "image", "url", "target", "members", "isbn", "publisher", "publicationDate", "pages", "duration", "language"}
    for item in catalog["items"]:
        expect(isinstance(item, dict) and {"id", "type", "title"} <= item.keys() <= fields, "invalid edition fields")
        expect((item["type"] in TYPES or ("editorial" in catalog and text(item["type"]) and re.fullmatch(r"[A-Za-z][A-Za-z0-9_-]{0,63}",item["type"]))) and text(item["id"]) and ID.fullmatch(item["id"]) and text(item["title"]) and (item["title"].strip() or item["type"] not in TYPES), "invalid edition identity")
        key = item["type"] + ":" + item["id"]
        expect(key not in keys, "duplicate edition identity")
        keys.add(key)
        expect(strings(item.get("authors", [])) and strings(item.get("readers", [])), "invalid author or narrator names")
        expect(all(text(item.get(k, "")) for k in ("age", "description", "subtitle", "url", "image", "isbn", "publisher", "publicationDate", "pages", "duration", "language")), "invalid edition metadata")
        if item.get("url"):
            url = urlsplit(item["url"])
            expect(url.scheme == "https" and url.netloc in {"books.yandex.ru", "bookmate.ru", "www.bookmate.ru", "bookmate.com", "www.bookmate.com"}
                   and not url.query and not url.fragment, "expected a public edition link")
        if item.get("image"):
            image(item["image"])
    if "editorial" in catalog:
        editorial=catalog["editorial"]
        expect(isinstance(editorial,dict) and set(editorial)=={"roots","showcases"},"invalid public navigation")
        def ident(node):
            return strings(node) and len(node)==3 and node[0]=="ru" and all(node)
        shows=editorial["showcases"]
        expect(isinstance(shows,list) and shows and all(isinstance(s,dict) and ident(s.get("key")) for s in shows),"invalid public showcases")
        identities={tuple(s["key"]) for s in shows}
        def links(nodes):
            return isinstance(nodes,list) and all(ident(k) and tuple(k) in identities for k in nodes)
        expect(len(identities)==len(shows) and links(editorial["roots"]),"invalid showcase identity")
        for row in catalog["items"]:
            expect("target" not in row or text(row["target"]) and row["target"] in keys,"unknown promoted item")
            expect(strings(row.get("members",[])) and all(k in keys for k in row.get("members",[])),"invalid resource members")
        for show in shows:
            expect(set(show)=={"key","title","sections","children"} and text(show["title"]) and links(show["children"])
                   and isinstance(show["sections"],list),"invalid public showcase layout")
            for sec in show["sections"]:
                expect(isinstance(sec,dict) and {"title","section","items"} <= set(sec) <= {"section","title","items","slug","section_type","objects_type"}
                       and all(text(sec[k]) for k in sec if k!="items") and isinstance(sec["items"],list)
                       and all(k is None or text(k) and k in keys for k in sec["items"]),"invalid editorial placements")
    for shelf in catalog["shelves"]:
        expect(isinstance(shelf, dict) and set(shelf) == {"title", "showcase", "section", "items"}, "invalid shelf fields")
        expect(text(shelf["title"]) and shelf["title"].strip() and text(shelf["section"]) and
               strings(shelf["showcase"]) and len(shelf["showcase"]) == 3 and shelf["showcase"][0] == "ru" and
               strings(shelf["items"]) and all(k in keys for k in shelf["items"]), "invalid placement or showcase")


def embed(path, store, allow_missing):
    from personal_assets import AssetUnavailable
    root = Path(path).resolve(strict=True)
    if (root / "public_books/catalog.json").is_file():
        root = root / "public_books"
    catalog = json.loads((root / "catalog.json").read_text(encoding="utf-8-sig"), object_pairs_hook=distinct_keys)
    local = {}
    missing = 0

    def cover(ref):
        nonlocal missing
        if ref in local:
            return
        declared = None
        if ref.startswith(STOCK):
            name = ref[len(STOCK):]
            expect(IMAGE.fullmatch(name), "invalid local cover filename")
            declared = name.split(".")[0]
            source, base = "covers/" + name, root
        else:
            location = urlsplit(ref)
            expect(location.scheme == "https" and location.hostname and location.username is None and not location.fragment,
                   "expected a local or public HTTPS cover")
            source, base = ref, None
        try:
            local[ref] = store.materialize(source, "image", base, expected_sha256=declared)
        except AssetUnavailable:
            if not allow_missing:
                raise
            local[ref] = ""
            missing += 1

    validate(catalog, cover)
    for item in catalog["items"]:
        if item.get("image"):
            item["image"] = local[item["image"]]
    return catalog, missing


def metrics(catalog):
    return {"mode": "anonymous", "shelves": len(catalog["shelves"]), "placements": sum(len(row["items"]) for row in catalog["shelves"]),
            "editions": sum(i["type"] in TYPES for i in catalog["items"]), "covers": sum(bool(i.get("image")) for i in catalog["items"]),
            "coverage": catalog["coverage"]}


def add_to_snapshot(folder, uid, output, public_books, allow_missing, bindings=None):
    """Add or replace the public storefront while retaining the verified owner's media."""
    import shutil
    import tempfile
    from personal_assets import PersonalAssets
    from personal_snapshot import _references, import_snapshot, verify_snapshot

    original = folder / "assets"
    verify_snapshot(original, uid)
    catalog = json.loads((original / "personal/catalog.json").read_bytes())
    with tempfile.TemporaryDirectory(prefix=".public-books-", dir=output) as temporary:
        assets = Path(temporary) / "assets"
        media = assets / "personal/assets"
        # Portable files must be independent of the source snapshot during verification.
        shutil.copytree(original / "personal/assets", media)
        added_artwork = None
        if public_books is not None:
            inputs = PersonalAssets(assets)
            catalog["publicBookShowcase"], missing = embed(public_books, inputs, allow_missing)
            added_artwork = inputs.artwork_report
            # A transferred catalog contains final bytes and aggregate counters. Its
            # original per-image hashes cannot be recovered to deduplicate two batches.
            earlier = catalog.pop("artwork", None)
            if earlier is not None and not earlier["unique_inputs"]:
                catalog["artwork"] = added_artwork
            missing_counts = catalog.get("availability", {}).get("missingMedia", {})
            missing_counts.pop("publicBooks", None)
            if missing:
                catalog.setdefault("availability", {}).setdefault("missingMedia", {})["publicBooks"] = {"image": missing}
            elif not missing_counts:
                catalog.pop("availability", None)
        from personal_storefront import compose
        catalog["storefront"] = compose(catalog, bindings=bindings, previous=catalog.get("storefront"))
        used = _references(catalog, uid)
        for path in media.iterdir():
            if path.name not in used:
                path.unlink()
        (assets / "personal/catalog.json").write_text(json.dumps(catalog, ensure_ascii=False, separators=(",", ":")) + "\n")
        updated, report = import_snapshot(assets, uid, output)
        if added_artwork is not None:
            report["public_artwork"] = added_artwork
        return updated, report
