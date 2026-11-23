"""Generate a synthetic, offline music-content-pack-kit layout for Android QA."""

import argparse
import hashlib
import json
from pathlib import Path
import runpy
import shutil

ROOT = Path(__file__).resolve().parents[1]
OWNER = "70000000000001"


def create(output, uid=OWNER, media=None):
    output = Path(output)
    directory = output / ("personalized-music-" + uid)
    directory.mkdir(parents=True, exist_ok=True)
    if media is None:
        media = output / "synthetic-sources"
        runpy.run_path(str(ROOT / "qa/create-personal-fixture.py"))["create"](media)
    assets = directory / "media"
    assets.mkdir(exist_ok=True)
    for name in ("portrait.png", "cutout.png", "cover.png", "preview.m4a"):
        shutil.copyfile(Path(media) / name, assets / name)
    artwork = '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><path d="M2 32Q16 0 52 4Q78 30 47 59Q19 75 2 32Z" fill="#ac648c"/></svg>'
    (assets / "shape.svg").write_text(artwork)
    (assets / "card.svg").write_text(artwork.replace("#ac648c", "#2b997d"))
    sha = hashlib.sha256((assets / "preview.m4a").read_bytes()).hexdigest()

    def write(name, value):
        p = directory / name
        p.parent.mkdir(exist_ok=True, parents=True)
        p.write_text(
            json.dumps({"schemaVersion": 1, "uid": uid, **value}, ensure_ascii=False), encoding="utf-8"
        )

    artist_names = [
        "Тестовая группа Кварц",
        "Синтетический артист Янтарь",
        "Проверочное очень длинное имя музыканта для многострочной подписи",
    ]
    artists, tracks, replies, rt, portraits = [], [], [], [], []
    metadata = {}
    for n, name in enumerate(artist_names):
        aid, tid, rid = "qa-artist-" + str(n), "qa-track-" + str(n), "qa-release-" + str(n)
        portrait = {"artistId": aid, "artistName": name, "portraitAvailable": n == 0}
        if n == 0:
            portrait.update(
                image="media/cutout.png", backgroundPhoto="media/portrait.png", pairId="pair-a"
            )
        else:
            portrait["omissionReason"] = "Synthetic fallback test"
        portraits.append(portrait)
        artists.append({"id": aid, "name": name, "wavePortrait": portrait})
        track = {
            "id": tid,
            "artistIds": [aid],
            "artist": name,
            "title": "Тестовая запись " + str(n + 1),
            "albumId": rid,
            "coverUrl": "media/cover.png",
            "audioUrl": "media/preview.m4a",
            "audioKind": "preview",
            "audioIsPreview": True,
            "audioMime": "audio/mp4",
            "audioSha256": sha,
            "durationSeconds": 31.0,
            "catalogDurationSeconds": 187,
            "artworkAverageColor": ["#F5002D", "#F53500", "#4238A1"][n],
        }
        if n < 2:
            track["artistPhotoUrl"] = "media/portrait.png"
        if n == 0:
            track.update(artistCutoutUrl="media/cutout.png", visualPairId="pair-a")
        tracks.append(track)
        replies.append(
            {
                "id": tid,
                "reply": "Проверочная реплика " + str(n),
                "replyExpanded": "Развёрнутый синтетический текст " + str(n),
                "replyLink": "Развернуть",
                "replyMeta": {"origin": "synthetic-fixture", "language": "ru"},
            }
        )
        rt.append(
            {
                "id": tid,
                "path": "media/preview.m4a",
                "sha256": sha,
                "kind": "preview",
                "preview": True,
                "durationSeconds": 31.0,
            }
        )
        metadata[tid] = {"albums": [{"id": rid, "title": "Проверочный альбом " + str(n)}]}
    tids = [t["id"] for t in tracks]
    main = {"id": "my-wave", "title": "Моя волна", "introTrackIds": tids, "poolTrackIds": tids}
    contexts, nested, visuals = [], [], []
    for n in range(10):
        cid = ("qa-context-" if n < 6 else "qa-nested-") + str(n)
        preview = tids[(n + 1) % 3]
        c = {
            "id": cid,
            "title": "Проверочная станция " + str(n + 1),
            "kind": "theme",
            "introTrackIds": tids,
            "previewTrackId": preview,
            "previewTrackIds": [preview],
            "poolTrackIds": tids,
        }
        visual = {
            "contextId": cid,
            "shapeKey": "jazz",
            "colorKey": "orchid",
            "baseColor": "#944C99",
            "additionalColor": "#D9C4DB",
            "shapeAsset": "media/shape.svg",
            "artworkAsset": "media/card.svg",
            "sourcePhoto": "media/portrait.png",
            "photoCrop": {"x": 0, "y": 0, "width": 1, "height": 1},
        }
        visuals.append(visual)
        (contexts if n < 6 else nested).append(c)
    origins = [c["id"] for c in contexts]
    more = [c["id"] for c in nested]
    write(
        "content-pack.json",
        {
            "mainWave": main,
            "tracks": tracks,
            "artists": artists,
            "contexts": contexts,
            "nestedContexts": nested,
            "nesting": {
                "eligibleByContext": {
                    "my-wave": origins,
                    origins[0]: more,
                    more[0]: [origins[0], more[1]],
                }
            },
            "assets": {
                "audioManifest": "runtime-audio-assets.json",
                "imageManifest": "artist-visuals.json",
                "replyManifest": "player-replies.json",
                "contextVisualManifest": "context-visuals.json",
            },
        },
    )
    write(
        "sources/source-evidence.json",
        {"status": "verified", "sources": [{"kind": "synthetic QA fixture"}]},
    )
    write("sources/track-metadata.json", {"tracks": metadata})
    write("runtime-audio-assets.json", {"tracks": rt})
    write("artist-visuals.json", {"artists": portraits})
    write("context-visuals.json", {"contexts": visuals})
    write("player-replies.json", {"origin": "synthetic-fixture", "tracks": replies})
    registry = output / "music-users.json"
    registry.write_text(
        json.dumps(
            {
                "schemaVersion": 1,
                "defaultUid": uid,
                "users": [
                    {
                        "uid": uid,
                        "status": "ready",
                        "directory": directory.name,
                        "name": "Синтетическая QA-сборка",
                    }
                ],
            },
            ensure_ascii=False,
        )
    )
    return directory / "content-pack.json", registry


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--media", type=Path, help="Reusable assets from qa/create-personal-fixture.py")
    args = parser.parse_args()
    create(args.output, media=args.media)
