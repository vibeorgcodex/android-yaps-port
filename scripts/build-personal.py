#!/usr/bin/env python3
"""Build one account's offline Android APK from its recommendation exports."""
import argparse
import fcntl
import hashlib
import json
import os
import re
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
from urllib.error import HTTPError, URLError
from urllib.parse import urljoin, urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener

import personal_bookmate
import personal_kinopoisk
import personal_music
from personal_sources import source_locations
from personal_attachments import Attachments, inventory_items
from personal_assets import AssetError, AssetUnavailable, PersonalAssets
from personal_snapshot import verify_snapshot

ROOT = Path(__file__).resolve().parents[1]
PROVIDERS = ("kinopoisk", "bookmate", "music")
SHELVES = ("cinema", "books", "audiobooks", "music")
PICTURES = ("image", "artistImage", "waveCutout", "cinemaLogo", "cinemaBackdrop")


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def read_source(location, service):
    """Tokens are used only on the explicitly configured export endpoint."""
    if not urlsplit(location).scheme:
        path = Path(location).resolve(strict=True)
        return json.loads(path.read_text(encoding="utf-8-sig"), object_pairs_hook=personal_kinopoisk.distinct_keys), path.parent
    parsed = urlsplit(location)
    if parsed.scheme != "https" or not parsed.hostname or parsed.username is not None or parsed.password is not None:
        raise ValueError("An export endpoint must use HTTPS without embedded credentials")
    headers = {"Accept": "application/json"}
    token = os.environ.get("YAPS_" + service.upper() + "_EXPORT_TOKEN")
    if token:
        headers["Authorization"] = "Bearer " + token
    try:
        with build_opener(NoRedirect).open(Request(location, headers=headers), timeout=30) as stream:
            data = stream.read(64 * 1024 * 1024 + 1)
    except HTTPError as error:
        raise ValueError(f"{service}: export endpoint returned HTTP {error.code}") from None
    except (URLError, OSError):
        raise ValueError(f"{service}: export endpoint unavailable") from None
    if len(data) > 64 * 1024 * 1024:
        raise ValueError(f"{service}: export metadata exceeds 64 MiB")
    try:
        return json.loads(data.decode("utf-8-sig"), object_pairs_hook=personal_kinopoisk.distinct_keys), None
    except (ValueError, UnicodeError):
        raise ValueError(f"{service}: expected a JSON export of the signed-in account") from None


def localize_item(item, materialize, overrides, optional_art=(), enrichment=None):
    def apply(field, kind):
        if field in overrides:
            directory, value = overrides[field]
            item[field] = materialize(value, kind, directory)
        elif item.get(field):
            try:
                item[field] = materialize(item[field], kind)
            except AssetError:
                if field not in optional_art:
                    raise
                item.pop(field,None)
                enrichment.stats["artUnavailable"] += 1

    for field in PICTURES:
        apply(field, "image")
    kind = item["type"]
    if kind == "book" and "textAsset" in overrides and "media" not in overrides:
        overrides = {**overrides, "media": overrides["textAsset"]}
    media_type = "video" if kind in {"movie", "series", "episode", "video", "ott-title", "ott-channel"} else "text" if kind == "book" else "audio"
    apply("media", media_type)
    if item.get("media"):
        for key in ("audioSha256", "mediaSha256"):
            if item.get(key) and Path(item["media"]).stem != item[key].lower():
                raise ValueError("Downloaded media differs from the owner’s declared SHA-256")
    else:
        item.pop("audioSha256", None)
        item.pop("mediaSha256", None)
    apply("textAsset", "text")


def normalized_source(name, location, uid, defer_music_files=False):
    location = str(location).replace("{uid}", uid)
    from personal_storefront import collect_evidence
    if name == "kinopoisk" and not urlsplit(location).scheme and Path(location).suffix.lower() in {".htm", ".html"}:
        base = Path(location).resolve(strict=True).parent
        normalized = personal_kinopoisk.load_ott_html(Path(location), uid)
        normalized["_storefrontEvidence"] = collect_evidence(name, None, normalized, uid, source_dir=base)
        return normalized, base
    payload, base = read_source(location, name)
    if name == "kinopoisk":
        normalized = personal_kinopoisk.normalize(payload, uid, asset_root=base, allow_temporary_media=True, defer_media_validation=True)
    elif name == "bookmate":
        normalized = personal_bookmate.normalize(payload, uid)
    else:
        normalized = personal_music.normalize(payload, uid, source_dir=base, allow_temporary_media=True,
                                              defer_media_validation=defer_music_files)
    normalized["_storefrontEvidence"] = collect_evidence(name, payload, normalized, uid, source_dir=base)
    return normalized, base


def ingest(name, location, uid, catalog, store, allow_missing_media, attachments, enrichment=None):
    location = str(location)
    normalized, base = normalized_source(name, location, uid, bool(attachments.entries) or allow_missing_media)
    if enrichment is not None:
        enrichment.apply(name, normalized)
    visited = set()
    resolved = {}

    def materialize(value, kind, override_base=None):
        directory = override_base if override_base is not None else base
        ref = urljoin(location, value) if directory is None else value
        key = (kind, directory, ref)
        if key not in resolved:
            try:
                resolved[key] = store.materialize(ref, kind, directory)
            except AssetUnavailable:
                if override_base is not None or not allow_missing_media:
                    raise
                missing = catalog.setdefault("availability", {}).setdefault("missingMedia", {}).setdefault(name, {})
                missing[kind] = missing.get(kind, 0) + 1
                resolved[key] = ""
        return resolved[key]

    def collect(entries):
        for item in entries:
            # Providers can reuse a dictionary for a track in several shelves.
            if id(item) not in visited:
                localize_item(item, materialize, attachments.find(name, item),
                              enrichment.optional.get(id(item), ()) if enrichment else (), enrichment)
                visited.add(id(item))

    extra = normalized.get("items", [])
    if extra:
        known = {(i["type"], i["id"]) for i in catalog.get("items", [])}
        for item in extra:
            key = (item["type"], item["id"])
            if key in known:
                continue
            collect([item])
            catalog.setdefault("items", []).append(item)
            known.add(key)
    for service in SHELVES:
        if service in normalized:
            for shelf in normalized[service]:
                collect(shelf["items"])
            catalog["shelves"][service] = normalized[service]
    for item in normalized.get("stations", []):
        collect([item])
        catalog["stations"].append(item)
    for key, entries in normalized.get("children", {}).items():
        collect(entries)
        if key in catalog["children"]:
            raise ValueError("Conflicting contents for the same personal collection")
        catalog["children"][key] = entries
    if "musicWave" in normalized:
        wave = normalized["musicWave"]
        for context in wave["contexts"].values():
            if context.get("item"):
                collect([context["item"]])
            for field in ("shapeAsset", "image", "artworkAsset"):
                if context.get(field):
                    context[field] = materialize(context[field], "image")
        catalog["musicWave"] = wave
    return normalized.get("_storefrontEvidence", {})


def locate_folder(folder, uid, explicit=()):
    sources = {
        "kinopoisk": ("kinopoisk.json", "kinopoisk/export.json", "kinopoisk/OTT.html", "OTT.html"),
        "bookmate": ("bookmate.json", "bookmate/export.json"),
        "music": ("music.json", "music/export.json", "music/content-pack.json", "music/music-users.json",
                  f"music/personalized-music-{uid}/content-pack.json", f"personalized-music-{uid}/content-pack.json",
                  "content-pack.json", "music-users.json"),
    }
    found = {}
    for provider, paths in sources.items():
        if provider in explicit:
            continue
        matches = [folder / p for p in paths if (folder / p).is_file()]
        if len(matches) > 1 and provider != "music":
            raise ValueError(f"Multiple {provider} inputs; select one explicitly")
        if matches:
            found[provider] = str(matches[0])
    return found


def load_bindings(location, uid):
    if location is None:
        return None
    data = json.loads(Path(location).read_text(encoding="utf-8-sig"), object_pairs_hook=personal_kinopoisk.distinct_keys)
    if not isinstance(data, dict) or data.get("ownerUid") != uid:
        raise ValueError("Storefront bindings belong to a different owner")
    return data


def prepare(uid, locations, output, allow_missing_media=False, source_folder=None, public_books=None, bindings_path=None, *, enrich_metadata=False, enrichment_budget=32):
    dest = Path(output)
    dest.mkdir(parents=True, exist_ok=True, mode=0o700)
    with tempfile.TemporaryDirectory(prefix=".prepare-", dir=dest) as temporary:
        staged = Path(temporary) / "assets"
        (staged / "personal").mkdir(parents=True)
        store = PersonalAssets(staged)
        catalog = {"schemaVersion": 1, "ownerUid": uid, "shelves": {k: [] for k in SHELVES},
                   "stations": [], "children": {}}
        active = [k for k in PROVIDERS if locations.get(k)]
        if not active and public_books is None:
            raise ValueError("Нет экспорта владельца. Укажите --kinopoisk, --bookmate или --music либо настройте YAPS_*_EXPORT. APK не создан.")
        attachments = Attachments(uid, locations, source_folder)
        evidence = []
        from personal_enrichment import Enricher
        enrichment = Enricher(enrichment_budget) if enrich_metadata else None
        for name in active:
            evidence.append(ingest(name, locations[name], uid, catalog, store, allow_missing_media, attachments, enrichment))
        attachments.check_all_used()
        if public_books is not None:
            from personal_public_books import embed
            catalog["publicBookShowcase"], missing = embed(public_books, store, allow_missing_media)
            if missing:
                catalog.setdefault("availability", {}).setdefault("missingMedia", {})["publicBooks"] = {"image": missing}
        from personal_storefront import compose
        catalog["storefront"] = compose(catalog, bindings=load_bindings(bindings_path, uid), evidence=evidence)
        catalog["artwork"] = store.artwork_report
        encoded = (json.dumps(catalog, ensure_ascii=False, separators=(",", ":")) + "\n").encode()
        (staged / "personal/catalog.json").write_bytes(encoded)
        digest = hashlib.sha256(encoded).hexdigest()
        folder = dest / digest
        # Immutable snapshot. Failed downloads or a concurrent run never expose a partial pack.
        with (dest / ".prepare.lock").open("a") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            if folder.is_symlink():
                raise ValueError("Invalid immutable snapshot destination")
            if folder.exists():
                verified = verify_snapshot(folder / "assets", uid)
                if verified["catalog_sha256"] != digest:
                    raise ValueError("Stored snapshot differs from the normalized input")
            else:
                verify_snapshot(staged, uid)
                snapshot = Path(temporary) / "snapshot"
                snapshot.mkdir()
                staged.rename(snapshot / "assets")
                snapshot.rename(folder)
        counts = {key: {"shelves": len(v), "items": sum(len(s["items"]) for s in v)}
                  for key, v in catalog["shelves"].items()}
        return folder, {"sources": active, "shelves": counts, "stations": len(catalog["stations"]),
                        "asset_files": store.count, "asset_bytes": store.bytes, "catalog_sha256": digest,
                        "artwork": catalog["artwork"],
                        **({"enrichment": dict(enrichment.stats)} if enrichment else {}),
                        **({"availability": catalog["availability"]} if "availability" in catalog else {})}


def coverage(catalog):
    """Count offline features on distinct entities; duplicated shelf slots are reported separately."""
    grouped = {service: {} for service in SHELVES}
    def add(service, item):
        features = grouped[service].setdefault((item["type"], item["id"]), set())
        if item.get("image"):
            features.add("covers")
        if item.get("media") or (item["type"] == "book" and item.get("textAsset")):
            features.add("readable" if item["type"] == "book" else "playable")
    for service, shelves in catalog["shelves"].items():
        for row in shelves:
            for item in row["items"]:
                add(service, item)
    for items in catalog["children"].values():
        for item in items:
            kind = item["type"]
            service = "books" if kind == "book" else "audiobooks" if kind == "audiobook" else (
                "cinema" if kind.startswith("ott-") or kind in {"movie", "series", "video", "episode"} else "music")
            add(service, item)
    return {service: {"distinct_items": len(items), **{
                key: sum(key in features for features in items.values())
                for key in ("covers", "readable", "playable")}}
            for service, items in grouped.items()}


def assemble(folder, uid, report, with_tests=False):
    owner_key = hashlib.sha256(uid.encode()).hexdigest()[:16]
    gradle = ROOT / "gradlew"
    env = dict(os.environ)
    managed = Path("/workspace/.android-yaps-toolchain")
    if not env.get("YAPS_ANDROID_TOOLCHAIN") and managed.is_dir():
        env["YAPS_ANDROID_TOOLCHAIN"] = str(managed)
    if env.get("YAPS_ANDROID_TOOLCHAIN"):
        gradle = ROOT / "scripts/gradle-android-linux.sh"
        sdk = Path(env["YAPS_ANDROID_TOOLCHAIN"]) / "sdk"
    else:
        sdk_arg = env.get("ANDROID_HOME") or env.get("ANDROID_SDK_ROOT")
        if not sdk_arg:
            raise ValueError("Set ANDROID_HOME or YAPS_ANDROID_TOOLCHAIN to the configured Android SDK")
        sdk = Path(sdk_arg)
    assets = folder / "assets"
    with (folder / ".assemble.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        verify_snapshot(assets, uid)
        tasks = [":app:assemblePersonalRelease"]
        if with_tests:
            tasks.append(":app:assemblePersonalDebugAndroidTest")
        subprocess.run([str(gradle), "--max-workers=2", f"-PpersonalAssets={assets}", *tasks],
                       cwd=ROOT, env=env, check=True)
        variants = ROOT / "app/build/personal-variants" / owner_key / folder.name / "outputs/apk"
        outputs = variants / "personal/release"
        metadata = json.loads((outputs / "output-metadata.json").read_text())
        apk = outputs / "app-personal-release.apk"
        package = "org.vibeorg.yaps.personal.u" + owner_key
        verified = subprocess.check_output([sys.executable, ROOT / "qa/verify-release.py", apk, "--package", package,
                                            "--tools", sdk / "build-tools/36.0.0", "--personal-assets", assets], text=True)
        info = json.loads(verified)
        if metadata["applicationId"] != package or metadata["variantName"] != "personalRelease":
            raise ValueError("Unexpected personal variant in Gradle output")
        result = folder / ("ProtoPlus-Personal-" + info["version_name"] + ".apk")
        with tempfile.NamedTemporaryFile(dir=folder, delete=False) as f:
            tmp = Path(f.name)
        try:
            shutil.copyfile(apk, tmp)
            tmp.replace(result)
        finally:
            tmp.unlink(missing_ok=True)
        (folder / (result.name + ".sha256")).write_text(info["apk_sha256"] + "  " + result.name + "\n")
        report.update(apk=str(result), apk_sha256=info["apk_sha256"], version=info["version_name"])
        if with_tests:
            report["test_apk"] = str(variants / "androidTest/personal/debug/app-personal-debug-androidTest.apk")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--uid", required=True)
    parser.add_argument("--folder", type=Path, help="owner's source folder or portable offline snapshot")
    for name in PROVIDERS:
        parser.add_argument("--" + name, help="owner-bound JSON file or an authorized account export HTTPS URL")
    parser.add_argument("--output", type=Path, default=ROOT / "build/personal", help="private output directory")
    parser.add_argument("--storefront", type=Path, help="private mapping of actual source shelves, mix candidates and history")
    parser.add_argument("--enrich-metadata",action="store_true",help="Fill missing data for exact public Kinopoisk/Deezer IDs while preparing raw exports")
    parser.add_argument("--enrichment-budget",type=int,default=32,help="Maximum public metadata requests for this import")
    parser.add_argument("--public-books", type=Path, help="add the supplied anonymous public_books storefront separately from personal recommendations")
    parser.add_argument("--inventory", action="store_true", help="list normalized type, id and title without fetching referenced media or assembling an APK")
    parser.add_argument("--prepare-only", action="store_true", help="validate and package the catalog without Gradle")
    parser.add_argument("--allow-missing-media", action="store_true", help="Keep metadata for unavailable referenced files and record missing counts")
    parser.add_argument("--bundle", type=Path, help="Create a portable private ZIP of the verified catalog and media")
    parser.add_argument("--with-tests", action="store_true", help="also assemble instrumentation for this exact application ID")
    args = parser.parse_args()
    os.umask(0o077)
    try:
        uid = args.uid
        if args.enrichment_budget < 0:
            raise ValueError("The metadata request budget must be nonnegative")
        if not re.fullmatch(r"[0-9]{1,20}", uid):
            raise ValueError("UID must contain 1 to 20 ASCII digits")
        out = args.output.resolve()
        if out.is_relative_to(ROOT) and not out.is_relative_to(ROOT / "build"):
            raise ValueError("Inside this repository use build/ for private outputs")
        raw = args.folder.absolute() if args.folder else None
        if raw and raw != raw.resolve(strict=True):
            raise ValueError("Select the actual input directory or ZIP without symlinks")
        is_zip = raw and raw.is_file() and raw.suffix.lower() == ".zip"
        if is_zip or (raw and any((raw / manifest).is_file() for manifest in ("assets/personal/catalog.json", "personal/catalog.json"))):
            if args.enrich_metadata:
                raise ValueError("--enrich-metadata applies only to raw exports; an offline snapshot is already sealed")
            from personal_snapshot import import_snapshot
            if any(getattr(args, name) for name in PROVIDERS):
                raise ValueError("Choose either a complete offline snapshot or new source exports")
            if is_zip:
                from personal_snapshot import unpack_bundle
                with tempfile.TemporaryDirectory() as stage:
                    folder, report = import_snapshot(unpack_bundle(raw, Path(stage), uid), uid, out)
            else:
                folder, report = import_snapshot(raw, uid, out)
            manifest = json.loads((folder / "assets/personal/catalog.json").read_bytes())
            if args.public_books or args.storefront or "storefront" not in manifest:
                from personal_public_books import add_to_snapshot
                folder, report = add_to_snapshot(folder, uid, out, args.public_books, args.allow_missing_media,
                                                 bindings=load_bindings(args.storefront, uid))
        else:
            if raw and not raw.is_dir():
                raise ValueError("--folder expects a directory or a prepared ZIP")
            explicit = {name: getattr(args, name) for name in PROVIDERS if getattr(args, name)}
            locations = locate_folder(raw, uid, explicit) if raw else {}
            locations.update(explicit)
            public_books = args.public_books
            if public_books is None and raw and (raw / "public_books/catalog.json").is_file():
                public_books = raw / "public_books"
            bindings = args.storefront or (raw / "storefront.json" if raw and (raw / "storefront.json").is_file() else None)
            with source_locations(uid, locations, out) as collected:
                if args.inventory:
                    if not collected:
                        raise ValueError("Select an owner export for the inventory")
                    found = []
                    for name, location in collected.items():
                        found.extend(inventory_items(normalized_source(name, location, uid, True)[0]))
                    print(json.dumps(found, ensure_ascii=False, indent=2))
                    return 0
                folder, report = prepare(uid, collected, out, args.allow_missing_media, source_folder=raw, public_books=public_books, bindings_path=bindings,
                                         enrich_metadata=args.enrich_metadata, enrichment_budget=args.enrichment_budget)
        if args.inventory:
            catalog = json.loads((folder / "assets/personal/catalog.json").read_bytes())
            print(json.dumps(list(inventory_items({**catalog, **catalog["shelves"]})), ensure_ascii=False, indent=2))
            return 0
        if args.bundle:
            from personal_snapshot import create_bundle
            bundle = args.bundle.resolve()
            if bundle.is_relative_to(ROOT) and not bundle.is_relative_to(ROOT / "build"):
                raise ValueError("Inside this repository use build/ for private bundles")
            if bundle.is_relative_to(folder / "assets") or bundle == raw:
                raise ValueError("Choose a ZIP destination outside the imported assets")
            report["bundle"] = str(create_bundle(folder / "assets", bundle, uid))
        catalog = json.loads((folder / "assets/personal/catalog.json").read_bytes())
        report["offline_content"] = coverage(catalog)
        if "storefront" in catalog:
            front = catalog["storefront"]
            report["home"] = {"mix": len(front["mix"]), "recently": len(front["recently"]),
                              "sections": [{"id": row["id"], "items": len(row["items"])} for row in front["home"]]}
        if "publicBookShowcase" in catalog:
            from personal_public_books import metrics
            report["public_book_showcase"] = metrics(catalog["publicBookShowcase"])
        if "availability" in catalog:
            report["availability"] = catalog["availability"]
        if not args.prepare_only:
            assemble(folder, uid, report, args.with_tests)
        report["snapshot"] = str(folder)
        report["transfer_folder"] = str(folder / "assets")
        print(json.dumps(report, ensure_ascii=False, indent=2))
    except (ValueError, OSError, RuntimeError, subprocess.SubprocessError) as error:
        print(f"Personal build: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
