"""Read an assembled music-content-pack-kit directory. Source manifests stay private."""

import hashlib
import json
import math
import re
from pathlib import Path
from urllib.parse import urlsplit

if __package__:
    from .personal_kinopoisk import distinct_keys, label, public_url
else:
    from personal_kinopoisk import distinct_keys, label, public_url


def kit_uid(value):
    if type(value) not in (str, int) or not re.fullmatch(r"[0-9]{1,20}", str(value)):
        raise ValueError("Kit owner requires 1–20 ASCII digits")
    return str(value)


def check_uid(doc, expected):
    if not isinstance(doc, dict) or kit_uid(doc.get("uid")) != expected:
        raise ValueError("Music kit manifest belongs to a different UID")
    for alias in ("ownerUid", "realUid"):
        if doc.get(alias) is not None and kit_uid(doc[alias]) != expected:
            raise ValueError("Conflicting owner identities in music kit")


def records(value, field):
    if not isinstance(value, list) or any(not isinstance(row, dict) for row in value):
        raise ValueError(f"Music kit {field} must be an ordered array of objects")
    return value


def value_id(value):
    if (
        type(value) not in (str, int)
        or not str(value).strip()
        or any(ch in str(value) for ch in ":\r\n\t")
    ):
        raise ValueError("Music kit has an invalid item identifier")
    return str(value).strip()


def index(rows, key="id"):
    result = {}
    for row in rows:
        ident = value_id(row.get(key))
        if ident in result:
            raise ValueError("Music kit repeats an item identifier")
        result[ident] = row
    return result


def text_fields(source, names):
    return {key: val for key in names if isinstance(val := source.get(key), str) and val.strip()}


def color(value):
    if value is None or value == "":
        return None
    if not isinstance(value, str) or not re.fullmatch(r"#[a-fA-F0-9]{6}", value):
        raise ValueError("Music kit expects a six-digit RGB color")
    return value


def ids(values, known, where):
    if not isinstance(values, list):
        raise ValueError(f"{where} needs an ordered list of IDs")
    result = [value_id(n) for n in values]
    if any(n not in known for n in result):
        raise ValueError(f"{where} references an unknown member")
    return result


def local(directory, value, require_file=True):
    if (
        not isinstance(value, str)
        or not value.strip()
        or urlsplit(value).scheme
        or urlsplit(value).netloc
    ):
        raise ValueError("Music kit expects a local relative file")
    rel = Path(value)
    if rel.is_absolute() or ".." in rel.parts or "\\" in value or "\x00" in value:
        raise ValueError("Unsafe relative path in music kit")
    path = (directory / rel).resolve()
    if not path.is_relative_to(directory) or (require_file and not path.is_file()):
        raise ValueError("Music kit missing referenced media or companion file")
    return path


def read(path):
    with path.open(encoding="utf-8-sig") as stream:
        return json.load(stream, object_pairs_hook=distinct_keys)


def crop(value):
    if value is None:
        return None
    if not isinstance(value, dict):
        raise ValueError("Invalid kit crop rectangle")
    keys = ("x", "y", "width", "height")
    if not all(type(value.get(k)) in (float, int) and math.isfinite(value[k]) for k in keys):
        raise ValueError("Kit crop is missing a finite coordinate")
    return {k: value[k] for k in keys}


class Kit:
    def __init__(self, payload, uid, source_dir, temporary, defer_media):
        if source_dir is None:
            raise ValueError(
                "Give --music a local content-pack.json or music-users.json with its companions"
            )
        self.base = Path(source_dir).resolve()
        self.directory = self.base
        self.uid = kit_uid(uid)
        self.temporary = temporary
        self.defer_media = defer_media
        if "users" in payload and "mainWave" not in payload:
            matches = [
                u for u in records(payload["users"], "users") if kit_uid(u.get("uid")) == self.uid
            ]
            if len(matches) != 1:
                raise ValueError("Music registry has no unique entry for the requested UID")
            if matches[0].get("status") not in (None, "ready"):
                raise ValueError("Requested music registry entry is not ready")
            name = matches[0].get("directory")
            if not isinstance(name, str) or not name:
                raise ValueError("Music registry entry needs a local directory")
            path = local(self.base, name + "/content-pack.json")
            self.directory = path.parent
            payload = read(path)
        check_uid(payload, self.uid)
        if payload.get("schemaVersion") != 1:
            raise ValueError("Unsupported music kit schemaVersion")
        self.pack = payload
        self.assets = payload.get("assets", {})
        self.sources = payload.get("sources", {})
        if not isinstance(self.assets, dict) or not isinstance(self.sources, dict):
            raise ValueError("Invalid kit manifest references")

    def companion(self, ref, default, *, required=False):
        if ref is None and not required and not (self.directory / default).is_file():
            return {}
        doc = read(local(self.directory, ref or default))
        check_uid(doc, self.uid)
        return doc

    def media(self, ref, *, checksum=None):
        if not ref:
            return None
        if not isinstance(ref, str):
            raise ValueError("Invalid kit media reference")
        if checksum is not None and (not isinstance(checksum, str) or not re.fullmatch("[a-fA-F0-9]{64}", checksum)):
            raise ValueError("Invalid SHA-256 in music kit")
        if urlsplit(ref).scheme:
            return public_url(ref, "music media", self.temporary)
        path = local(self.directory, ref, require_file=not self.defer_media)
        if checksum is not None:
            if self.defer_media:
                # The owner may explicitly replace this reference. The packager hashes the selected bytes.
                return path.relative_to(self.base).as_posix()
            with path.open("rb") as src:
                h = hashlib.sha256()
                for block in iter(lambda: src.read(262144), b""):
                    h.update(block)
            if h.hexdigest() != checksum.lower():
                raise ValueError("Music kit media does not match its published SHA-256")
        return path.relative_to(self.base).as_posix()

    def build(self):
        pack = self.pack
        tracks = records(pack.get("tracks"), "tracks")
        if not tracks or any(not t.get("audioUrl") for t in tracks):
            raise ValueError("Music kit has no playable audio for one or more tracks")
        if pack.get("example") and not pack.get("realUid"):
            # The kit ships redacted examples. Keep their aliases and fail on stripped files.
            for t in tracks:
                self.media(t["audioUrl"])
        evidence = self.companion(
            self.sources.get("sourceEvidence"), "sources/source-evidence.json", required=True
        )
        if evidence.get("status") not in ("verified", "partial_verified"):
            raise ValueError(
                "Music kit needs verified or partial_verified source evidence for its exact owner"
            )
        for field, filename in [
            ("curation", "sources/curation.json"),
            ("profile", "profile.json"),
            ("validation", "validation-report.json"),
        ]:
            self.companion(self.sources.get(field), filename)
        artists = index(records(pack.get("artists"), "artists"))
        raw_tracks = index(tracks)
        nesting = pack.get("nesting", {})
        if not isinstance(nesting, dict) or not isinstance(nesting.get("contextAliases", {}), dict):
            raise ValueError("Invalid music kit nesting metadata")
        aliases = {
            **nesting.get("contextAliases", {}),
            "nested-emo": "emo-2000s",
            "nested-russian": "russian-scene",
        }
        self.aliases = {value_id(k): value_id(v) for k, v in aliases.items()}
        context_rows = records(pack.get("contexts"), "contexts")
        nested_rows = records(pack.get("nestedContexts", []), "nestedContexts")
        main = pack.get("mainWave")
        if not isinstance(main, dict):
            raise ValueError("Music kit lacks mainWave")
        main = {**main, "id": self.context_id(main.get("id"))}
        context_rows = [{**row, "id": self.context_id(row.get("id"))} for row in context_rows]
        used = {main["id"], *(row["id"] for row in context_rows)}
        unique_nested = []
        for row in nested_rows:
            cid = self.context_id(row.get("id"))
            if cid not in used:
                unique_nested.append({**row, "id": cid})
                used.add(cid)
        nested_rows = unique_nested
        raw_contexts = index([main, *context_rows, *nested_rows])
        replies_manifest = self.companion(self.assets.get("replyManifest"), "player-replies.json")
        replies = index(records(replies_manifest.get("tracks", []), "player replies"))
        if replies and set(replies) != raw_tracks.keys():
            raise ValueError("Reply manifest must cover exactly the pack tracks")
        visual_manifest = self.companion(
            self.assets.get("contextVisualManifest"), "context-visuals.json"
        )
        visuals = {
            self.context_id(k): v
            for k, v in index(
                records(visual_manifest.get("contexts", []), "context visuals"), "contextId"
            ).items()
        }
        runtime = self.companion(self.assets.get("audioManifest"), "runtime-audio-assets.json")
        runtime_tracks = index(records(runtime.get("tracks", []), "runtime audio"))
        if runtime and runtime_tracks.keys() != raw_tracks.keys():
            raise ValueError("Runtime audio manifest refers to different tracks")
        portraits = self.companion(self.assets.get("imageManifest"), "artist-visuals.json")
        portrait_list = portraits.get("artists", [])
        portraits_by_id = index(records(portrait_list, "artist visuals"), "artistId")
        if portraits_by_id.keys() - artists.keys() or visuals.keys() - raw_contexts.keys():
            raise ValueError("Visual companion references an unknown catalog item")
        metadata = self.companion(None, "sources/track-metadata.json").get("tracks", {})
        if not isinstance(metadata, dict):
            raise ValueError("Invalid music track metadata index")
        artist_tiles = {}
        for aid, row in artists.items():
            tile = {"type": "artist", "id": aid, "title": label(row.get("name"), "artist.name")}
            v = row.get("wavePortrait") or portraits_by_id.get(aid) or {}
            if v.get("artistId") is not None and value_id(v["artistId"]) != aid:
                raise ValueError("Kit portrait points to a different artist")
            if v.get("portraitAvailable"):
                img, cut = self.media(v.get("backgroundPhoto")), self.media(v.get("image"))
                if not img or not cut or cut == img:
                    raise ValueError(
                        "Declared artist portrait must contain separate photo and cutout assets"
                    )
                tile.update(image=img, waveCutout=cut)
            artist_tiles[aid] = tile
        album_rows = index(records(pack.get("albums", []), "albums"))
        albums, track_tiles, children = {}, {}, {}
        for tid, t in raw_tracks.items():
            aids = ids(t.get("artistIds"), artists, "track artistIds")
            if not aids:
                raise ValueError("Music kit track lacks its artist")
            cover = self.media(t.get("coverUrl"))
            rt = runtime_tracks.get(tid, {})
            if rt and rt.get("path") != t.get("audioUrl"):
                raise ValueError("Runtime audio does not match the track reference")
            hashes = [value for value in (t.get("audioSha256"), rt.get("sha256")) if value is not None]
            if any(not isinstance(value, str) or not re.fullmatch("[a-fA-F0-9]{64}", value) for value in hashes):
                raise ValueError("Invalid SHA-256 in music kit")
            if len({value.lower() for value in hashes}) > 1:
                raise ValueError("Conflicting music kit audio hashes")
            audio = self.media(t.get("audioUrl"), checksum=hashes[0] if hashes else None)
            preview = t.get("audioIsPreview", rt.get("preview"))
            duration = t.get("durationSeconds", rt.get("durationSeconds"))
            if (
                not cover
                or not audio
                or type(preview) is not bool
                or type(duration) not in (float, int)
                or not math.isfinite(duration)
                or duration <= 0
            ):
                raise ValueError(
                    "Music track needs a cover, playable audio, measured duration and full/preview flag"
                )
            if (
                rt.get("durationSeconds") is not None
                and abs(float(rt["durationSeconds"]) - duration) > 0.1
            ):
                raise ValueError("Runtime manifest and track disagree on the length of playable audio")
            if rt and (
                rt.get("preview", preview) != preview
                or rt.get("kind", t.get("audioKind")) != t.get("audioKind", rt.get("kind"))
            ):
                raise ValueError("Contradictory runtime audio flags")
            if t.get("audioKind") in ("full", "preview") and (t["audioKind"] == "preview") != preview:
                raise ValueError("Contradictory track audio kind")
            a = artist_tiles[aids[0]]
            album_id = value_id(t["albumId"]) if t.get("albumId") is not None else None
            tile = {
                "type": "track",
                "id": tid,
                "title": label(t.get("title"), "track.title"),
                "media": audio,
                "image": cover,
                "artistId": aids[0],
                "subtitle": label(t["artist"], "track artist")
                if t.get("artist")
                else ", ".join(artist_tiles[i]["title"] for i in aids),
                "audioIsPreview": preview,
                "duration": max(1, round(duration)),
                "durationSeconds": duration,
            }
            tile.update(text_fields(t, ("audioMime", "audioKind", "visualPairId")))
            if t.get("audioSha256") or rt.get("sha256"):
                tile["audioSha256"] = t.get("audioSha256") or rt["sha256"]
            if t.get("url"):
                tile["url"] = public_url(t["url"], "track url")
            if album_id:
                tile["relatedId"] = album_id
                album_data = next(
                    (
                        al
                        for al in metadata.get(tid, {}).get("albums", [])
                        if str(al.get("id")) == album_id
                    ),
                    {},
                )
                release = next(
                    (
                        c
                        for c in raw_contexts.values()
                        if c.get("kind") == "release" and str(c.get("albumId")) == album_id
                    ),
                    {},
                )
                album_record = album_rows.get(album_id, {})
                title = (
                    t.get("albumTitle")
                    or album_record.get("title")
                    or album_data.get("title")
                    or release.get("title")
                )
                if title:
                    tile["albumTitle"] = label(title, "album title")
                # A delivered runtime archive can omit the metadata cache. Keep its real
                # release ID and cover visible even when the provider did not export a name.
                album = albums.setdefault(
                    album_id,
                    {
                        "type": "album",
                        "id": album_id,
                        "title": "Альбом " + album_id,
                        "image": self.media(album_record.get("coverUrl")) or cover,
                        "artistId": aids[0],
                        "subtitle": a["title"],
                    },
                )
                if title:
                    album["title"] = tile["albumTitle"]
                children.setdefault("album:" + album_id, []).append(tile)
            photo = self.media(t.get("artistPhotoUrl")) or a.get("image")
            cut = self.media(t.get("artistCutoutUrl")) or a.get("waveCutout")
            if photo:
                tile["artistImage"] = photo
            if cut:
                tile["waveCutout"] = cut
            if color(t.get("artworkAverageColor")):
                tile["waveBucket"] = t["artworkAverageColor"]
            r = replies.get(tid, {})
            for k in ("reply", "replyExpanded", "replyLink"):
                if r.get(k) and t.get(k) and r[k] != t[k]:
                    raise ValueError("Track and companion disagree on player reply")
                v = t.get(k) or r.get(k)
                if v:
                    tile[k] = label(v, "player reply")
            meta = t.get("replyMeta") or r.get("replyMeta") or {}
            tile["replyMeta"] = text_fields(
                meta, ["origin", "language", "authoringPolicy", "styleReferenceId"]
            )
            if replies_manifest.get("origin"):
                tile["replyMeta"].setdefault(
                    "origin", label(replies_manifest["origin"], "reply origin")
                )
            if not tile["replyMeta"]:
                tile.pop("replyMeta")
            track_tiles[tid] = tile
            for aid in aids:
                children.setdefault("artist:" + aid, []).append(tile)
        return self.wave(
            raw_contexts,
            main,
            context_rows,
            nested_rows,
            visuals,
            track_tiles,
            artist_tiles,
            albums,
            children,
        )

    def context_id(self, value):
        value = value_id(value)
        seen = set()
        while value in self.aliases:
            if value in seen:
                raise ValueError("Kit context alias cycle")
            seen.add(value)
            value = self.aliases[value]
        return value

    def wave(self, raw, main, ordinary, nested, visuals, tracks, artists, albums, children):
        main_id = value_id(main["id"])
        ordinary_ids = [value_id(c["id"]) for c in ordinary]
        nested_ids = [value_id(c["id"]) for c in nested]
        contexts = {}
        station_tiles = {}
        for cid, c in raw.items():
            intro = ids(c.get("introTrackIds"), tracks, "introTrackIds")
            pool = ids(c.get("poolTrackIds"), tracks, "poolTrackIds")
            previews = ids(c.get("previewTrackIds", intro), tracks, "previewTrackIds")
            if (
                not intro
                or not pool
                or len(set(pool)) != len(pool)
                or not set(intro + previews).issubset(pool)
            ):
                raise ValueError("Invalid intro, preview or pool in music kit")
            visual = c.get("visual") or visuals.get(cid, {})
            if visual.get("contextId") is not None and self.context_id(visual["contextId"]) != cid:
                raise ValueError("Kit visual belongs to another context")
            if c.get("kind") == "artist":
                artist = value_id(c.get("artistId"))
                owned = {track["id"] for track in children.get("artist:" + artist, [])}
                if not set(pool).issubset(owned):
                    raise ValueError("Artist station contains another artist in its pool")
            if c.get("kind") == "release":
                album = value_id(c.get("albumId"))
                if any(tracks[tid].get("relatedId") != album for tid in pool):
                    raise ValueError("Release station contains tracks from another album")
            preview = value_id(
                c.get("previewTrackId") or visual.get("preferredPreviewTrackId") or intro[0]
            )
            if preview not in pool:
                raise ValueError("Displayed preview track is not in the context pool")
            queue = list(dict.fromkeys(intro + pool))
            if cid != main_id:
                offset = queue.index(preview)
                queue = queue[offset:] + queue[:offset]
            children["station:" + cid] = [tracks[i] for i in queue]
            lead = tracks[queue[0]]
            tile = {"type": "station", "id": cid, "title": label(c.get("title"), "context title")}
            tile.update(text_fields(c, ["description"]))
            if lead.get("artistId"):
                tile.update(artistId=lead["artistId"], subtitle=lead["subtitle"])
            for k in ("artistImage", "waveCutout"):
                if lead.get(k):
                    tile[k] = lead[k]
            desc = dict(
                introTrackIds=intro, previewTrackIds=previews, previewTrackId=preview, poolTrackIds=pool
            )
            desc.update(text_fields(c, ["kind", "shapeKey", "title", "description"]))
            desc.update(
                text_fields(
                    visual, ["shapeKey", "colorKey", "shapeLabel", "colorLabel", "presentation"]
                )
            )
            for k in ("artistId", "albumId"):
                if c.get(k) is not None:
                    desc[k] = value_id(c[k])
            for k, fallback in [
                ("baseColor", c.get("gradientColor")),
                ("additionalColor", None),
                ("darkAccent", c.get("darkAccent")),
                ("surfaceColor", None),
                ("textColor", None),
            ]:
                val = color(visual.get(k) or fallback)
                if val:
                    desc[k] = val
            if desc.get("baseColor"):
                tile["waveBucket"] = desc["baseColor"]
            if desc.get("additionalColor"):
                tile["waveRim"] = desc["additionalColor"]
            for k, src in [
                ("shapeAsset", "shapeAsset"),
                ("artworkAsset", "artworkAsset"),
                ("image", "sourcePhoto"),
            ]:
                val = self.media(visual.get(src))
                if val:
                    desc[k] = val
            if visual.get("photoCrop"):
                desc["photoCrop"] = crop(visual["photoCrop"])
            desc.setdefault("image", lead.get("artistImage") or lead["image"])
            tile["image"] = desc.get("artworkAsset") or desc["image"]
            if c.get("kind") == "release":
                tile["image"] = desc.get("artworkAsset") or lead["image"]
            desc["item"] = tile
            station_tiles[cid], contexts[cid] = tile, desc
        nest = self.pack.get("nesting", {})
        eligible = nest.get("eligibleByContext", {})
        if not isinstance(eligible, dict):
            raise ValueError("Invalid music kit nesting")
        links = {}
        for parent, destinations in eligible.items():
            parent = self.context_id(parent)
            if parent not in raw or not isinstance(destinations, list):
                raise ValueError("Unknown parent or invalid list in music kit nesting")
            linked = links.setdefault(parent, [])
            for ident in destinations:
                child = self.context_id(ident)
                if child not in raw:
                    raise ValueError("Unknown child in music kit nesting")
                if child != parent and child not in linked:
                    linked.append(child)
        top = [station_tiles[cid] for cid in [main_id, *ordinary_ids]]
        shelves = [
            {
                "id": "kit-contexts",
                "title": "Для вас",
                "items": [station_tiles[i] for i in ordinary_ids],
            },
            {"id": "kit-tracks", "title": "Треки", "items": list(tracks.values())},
            {"id": "kit-artists", "title": "Исполнители", "items": list(artists.values())},
        ]
        if albums:
            shelves.append({"id": "kit-albums", "title": "Альбомы", "items": list(albums.values())})
        return {
            "music": shelves,
            "stations": top,
            "children": children,
            "musicWave": {
                "mainId": main_id,
                "contextIds": ordinary_ids,
                "nestedContextIds": nested_ids,
                "eligibleByContext": links,
                "contexts": contexts,
            },
        }


def normalize_kit(payload, uid, source_dir, allow_temporary_media=False, defer_media_validation=False):
    return Kit(payload, uid, source_dir, allow_temporary_media, defer_media_validation).build()
