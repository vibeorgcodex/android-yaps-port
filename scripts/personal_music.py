#!/usr/bin/env python3
"""Normalize an owner's local music export for a Proto Plus personal content pack."""

import argparse
import hashlib
import json
import os
import plistlib
import re
from pathlib import Path, PurePosixPath
from urllib.parse import unquote, urlsplit
from xml.parsers.expat import ExpatError

if __package__:
    from .personal_music_kit import normalize_kit
    from .personal_kinopoisk import (
        distinct_keys,
        label,
        owner,
        public_url,
        verify_declared_owners,
        verify_owner,
        write_private,
    )
else:
    from personal_music_kit import normalize_kit
    from personal_kinopoisk import (
        distinct_keys,
        label,
        owner,
        public_url,
        verify_declared_owners,
        verify_owner,
        write_private,
    )

TYPES = {
    "artists": "artist",
    "tracks": "track",
    "albums": "album",
    "playlists": "playlist",
    "stations": "station",
}
HEADINGS = {"tracks": "Треки", "playlists": "Плейлисты", "albums": "Альбомы", "artists": "Исполнители"}
ART_FIELDS = ("image", "artistImage", "waveCutout")


def identifier(value, where):
    if (
        type(value) not in (int, str)
        or not str(value).strip()
        or any(c in ":\r\n\t" for c in str(value))
    ):
        raise ValueError(f"{where}: expected a stable identifier without a colon")
    return str(value).strip()


def array(value, where):
    if not isinstance(value, list):
        raise ValueError(f"{where}: expected an ordered array")
    return value


def resource(value, where, allow_temporary=False):
    raw = label(value, where)
    if raw.startswith("https://"):
        return public_url(raw, where, allow_temporary)
    parts = urlsplit(raw)
    decoded = unquote(raw)
    if (
        parts.scheme
        or parts.netloc
        or parts.query
        or parts.fragment
        or decoded.startswith("/")
        or "\\" in decoded
        or "\x00" in decoded
        or ".." in PurePosixPath(decoded).parts
    ):
        raise ValueError(f"{where}: expected a relative resource path or public HTTPS URL")
    return raw


def tile(raw, kind, where, allow_temporary_media):
    result = {
        "type": kind,
        "id": identifier(raw.get("id"), where + ".id"),
        "title": label(raw.get("title"), where + ".title"),
    }
    for key in ("subtitle", "description", "albumTitle"):
        if raw.get(key):
            result[key] = label(raw[key], where + "." + key)
    for key in ART_FIELDS:
        if raw.get(key):
            result[key] = resource(raw[key], where + "." + key, allow_temporary_media)
    if raw.get("preview"):
        if kind != "track":
            raise ValueError(f"{where}.preview: only track previews are playable")
        result["media"] = resource(raw["preview"], where + ".preview", allow_temporary_media)
    for key in ("audioSha256", "mediaSha256"):
        if key in raw:
            digest = raw[key]
            if kind != "track" or not isinstance(digest, str) or not re.fullmatch(r"[A-Fa-f0-9]{64}", digest):
                raise ValueError(f"{where}: invalid media SHA-256")
            result[key] = digest.lower()
    if raw.get("url"):
        result["url"] = public_url(raw["url"], where + ".url")
    if raw.get("waveBucket"):
        if not isinstance(raw["waveBucket"], str) or not re.fullmatch(
            r"#[0-9a-fA-F]{6}", raw["waveBucket"]
        ):
            raise ValueError(f"{where}.waveBucket: expected #RRGGBB")
        result["waveBucket"] = raw["waveBucket"]
    if "duration" in raw:
        if type(raw["duration"]) is not int or raw["duration"] < 0:
            raise ValueError(f"{where}.duration: expected whole seconds")
        result["duration"] = raw["duration"]
    return result


def apple_music(payload, source_dir):
    if ("xml" in payload) == ("xmlFile" in payload):
        raise ValueError("apple-music-xml needs exactly one of xml and xmlFile")
    if "xmlFile" in payload:
        if source_dir is None:
            raise ValueError("Read xmlFile with load_music_export(path, uid) or supply source_dir")
        relative = resource(payload["xmlFile"], "xmlFile")
        if urlsplit(relative).scheme:
            raise ValueError("xmlFile must point to a local Apple Music export")
        directory = Path(source_dir).resolve()
        target = (directory / relative).resolve()
        if not target.is_relative_to(directory) or not target.is_file():
            raise ValueError("Apple Music XML must be a file inside the export directory")
        xml = target.read_bytes()
    else:
        source = payload["xml"]
        if not isinstance(source, str) or not source.strip():
            raise ValueError("xml must contain an Apple Music XML export")
        xml = source.encode("utf-8")
    try:
        library = plistlib.loads(xml, fmt=plistlib.FMT_XML)
    except (
        ValueError,
        TypeError,
        AttributeError,
        OverflowError,
        plistlib.InvalidFileException,
        ExpatError,
    ) as exc:
        raise ValueError("Invalid Apple Music XML property list") from exc
    if not isinstance(library, dict) or not isinstance(library.get("Tracks"), dict):
        raise ValueError("Apple Music library must contain a Tracks dictionary")
    tracks, artists, playlists, aliases = [], {}, [], {}
    for index, (key, recording) in enumerate(library["Tracks"].items()):
        if not isinstance(recording, dict):
            raise ValueError(f"Apple Music track {index}: expected a dictionary")
        if any(
            recording.get(flag) for flag in ("Podcast", "Movie", "TV Show", "Audiobook", "Music Video")
        ):
            continue
        ref = identifier(
            recording.get("Persistent ID") or recording.get("Track ID") or key, "Apple Music track id"
        )
        item = {"id": ref, "title": recording.get("Name")}
        if recording.get("Artist"):
            name = label(recording["Artist"], "Apple Music artist")
            artist = "apple-artist-" + hashlib.sha256(name.encode("utf-8")).hexdigest()[:24]
            artists.setdefault(artist, {"id": artist, "title": name})
            item["artistIds"] = [artist]
        if recording.get("Album"):
            item["albumTitle"] = recording["Album"]
        if type(recording.get("Total Time")) is int:
            item["duration"] = recording["Total Time"] // 1000
        tracks.append(item)
        numeric = str(recording.get("Track ID", key))
        if numeric in aliases:
            raise ValueError("Duplicate Apple Music track ID")
        aliases[numeric] = ref
    for index, saved in enumerate(array(library.get("Playlists", []), "Apple Music Playlists")):
        if not isinstance(saved, dict):
            raise ValueError(f"Apple Music playlist {index}: expected a dictionary")
        if saved.get("Master") or saved.get("Folder") or saved.get("Distinguished Kind"):
            continue
        members = []
        for entry in array(saved.get("Playlist Items", []), f"Apple Music playlist {index}"):
            if not isinstance(entry, dict) or "Track ID" not in entry:
                raise ValueError(f"Apple Music playlist {index}: missing Track ID")
            ref = aliases.get(str(entry["Track ID"]))
            if ref is not None:
                members.append(ref)
        playlists.append(
            {
                "id": saved.get("Playlist Persistent ID") or saved.get("Playlist ID"),
                "title": saved.get("Name"),
                "trackIds": members,
            }
        )
    # Apple XML exports metadata and local library paths. Only owner-supplied
    # preview and artwork assets may become playable files in the Android pack.
    return {
        "artists": list(artists.values()),
        "tracks": tracks,
        "playlists": playlists,
        "stations": payload.get("stations", []),
    }


def normalize(payload, uid, *, source_dir=None, allow_temporary_media=False, defer_media_validation=False):
    """Validate the owner and preserve the exported shelf, playlist and station order."""
    if isinstance(payload, dict) and ("mainWave" in payload or "users" in payload):
        return normalize_kit(payload, uid, source_dir, allow_temporary_media, defer_media_validation)
    expected = owner(uid)
    if not isinstance(payload, dict):
        raise ValueError("Music export must be an object")
    verify_owner(payload.get("ownerUid"), expected, "music export")
    verify_declared_owners(payload, expected, "music export")
    fmt = payload.get("format", "music-export")
    if type(payload.get("schemaVersion", 1)) is not int or payload.get("schemaVersion", 1) != 1:
        raise ValueError("Unsupported music export schemaVersion")
    if fmt == "apple-music-xml":
        records = apple_music(payload, source_dir)
    elif fmt == "music-export":
        records = payload
        if not any(k in records for k in TYPES) and "shelves" not in payload:
            raise ValueError("Music export needs at least one collection or shelf")
    else:
        raise ValueError("Unsupported music export format")
    extras = payload.get("resources", {})
    if not isinstance(extras, dict):
        raise ValueError("resources must map type:id to artwork and preview fields")
    indexed, sources, grouped = {}, {}, {}
    for plural, kind in TYPES.items():
        grouped[plural] = []
        for index, raw in enumerate(array(records.get(plural, []), plural)):
            where = f"{plural}[{index}]"
            if not isinstance(raw, dict):
                raise ValueError(f"{where}: expected a music object")
            verify_declared_owners(raw, expected, where)
            key = kind + ":" + identifier(raw.get("id"), where + ".id")
            if key in indexed:
                raise ValueError(f"{where}: duplicate catalog ID")
            additional = extras.get(key, {})
            if not isinstance(additional, dict) or additional.keys() - {
                *ART_FIELDS,
                "preview",
                "waveBucket",
            }:
                raise ValueError(f"{where}: unsupported resource fields")
            entry = tile({**raw, **additional}, kind, where, allow_temporary_media)
            grouped[plural].append(entry)
            indexed[key], sources[key] = entry, raw
    if extras.keys() - indexed.keys():
        raise ValueError("Asset metadata points to a missing catalog item")

    def resolve(key, where):
        if not isinstance(key, str) or key not in indexed:
            raise ValueError(f"{where}: unresolved catalog reference")
        return indexed[key]

    children = {}
    for key, entry in indexed.items():
        raw = sources[key]
        if "artistIds" in raw:
            artists = [
                resolve("artist:" + identifier(v, "artistIds"), "artistIds")
                for v in array(raw["artistIds"], "artistIds")
            ]
            if artists:
                first = artists[0]
                entry["artistId"] = first["id"]
                entry.setdefault("subtitle", ", ".join(a["title"] for a in artists))
                if first.get("image"):
                    entry.setdefault("artistImage", first["image"])
                if entry["type"] == "track":
                    for artist in artists:
                        children.setdefault("artist:" + artist["id"], []).append(entry)
        if raw.get("albumId") is not None:
            album = resolve("album:" + identifier(raw["albumId"], "albumId"), "albumId")
            entry["relatedId"] = album["id"]
            entry.setdefault("albumTitle", album["title"])
            if album.get("image"):
                entry.setdefault("image", album["image"])
            if entry["type"] == "track":
                children.setdefault("album:" + album["id"], []).append(entry)
    for key, entry in indexed.items():
        raw = sources[key]
        if "trackIds" in raw:
            if entry["type"] == "track":
                raise ValueError("A track cannot contain tracks")
            children[key] = [
                resolve("track:" + identifier(v, "trackIds"), "trackIds")
                for v in array(raw["trackIds"], "trackIds")
            ]
    shelves = []
    if "shelves" in payload:
        for index, shelf in enumerate(array(payload["shelves"], "shelves")):
            where = f"shelves[{index}]"
            if not isinstance(shelf, dict):
                raise ValueError(f"{where}: expected a shelf")
            verify_declared_owners(shelf, expected, where)
            row = {
                "title": label(shelf.get("title"), where + ".title"),
                "items": [
                    resolve(ref, where + ".items")
                    for ref in array(shelf.get("items"), where + ".items")
                ],
            }
            if "id" in shelf:
                row["id"] = identifier(shelf["id"], where + ".id")
            shelves.append(row)
    else:
        shelves = [
            {"id": plural, "title": heading, "items": grouped[plural]}
            for plural, heading in HEADINGS.items()
            if grouped[plural]
        ]
    # Artist and album links can point to exported entities outside the owner's shelves.
    exposed = {entry["type"] + ":" + entry["id"] for shelf in shelves for entry in shelf["items"]}
    exposed.update(entry["type"] + ":" + entry["id"] for entries in children.values() for entry in entries)
    extra = [entry for key, entry in indexed.items() if entry["type"] != "station" and key not in exposed]
    return {"music": shelves, "stations": grouped["stations"], "children": children, **({"items": extra} if extra else {})}


def load_music_export(path, expected_uid):
    with Path(path).open(encoding="utf-8-sig") as stream:
        return normalize(
            json.load(stream, object_pairs_hook=distinct_keys),
            expected_uid,
            source_dir=Path(path).parent,
        )


def main():
    parser = argparse.ArgumentParser(description="Validate an owner-provided music export locally.")
    parser.add_argument("--input", required=True, type=Path)
    parser.add_argument("--uid-env", default="YAPS_PERSONAL_UID")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    try:
        result = load_music_export(args.input, os.environ.get(args.uid_env))
        if args.output:
            write_private(args.output, result)
    except (ValueError, OSError) as exc:
        parser.exit(2, f"Cannot import music export: {exc}\n")
    print(
        f"{len(result['music'])} shelves, {len(result['stations'])} stations, {len(result['children'])} linked containers"
    )


if __name__ == "__main__":
    main()
