#!/usr/bin/env python3
"""Build a signed personal APK from a copied, self-contained synthetic music-kit snapshot."""

import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import sys
import zipfile

from PIL import Image

from personal_music_kit_fixture import OWNER, create

ROOT = Path(__file__).resolve().parents[1]


def run(work):
    sources = work / "synthetic-input"
    subprocess.run(
        [sys.executable, ROOT / "qa/create-personal-fixture.py", "--output", sources], check=True
    )
    _, registry = create(work / "native-kit", media=sources)
    builder = [sys.executable, ROOT / "scripts/build-personal.py", "--uid", OWNER]
    generated = json.loads(
        subprocess.check_output(
            [
                *builder,
                "--kinopoisk",
                sources / "OTT.html",
                "--bookmate",
                sources / "bookmate.json",
                "--music",
                registry,
                "--output",
                work / "generated",
                "--prepare-only",
            ],
            text=True,
        )
    )
    snapshot = Path(generated["snapshot"])
    digest = generated["catalog_sha256"]
    copied = work / "transfer" / digest
    shutil.copytree(snapshot / "assets", copied / "assets", dirs_exist_ok=True)
    portable = [*builder, "--folder", copied, "--output", work / "rebuilt"]
    verified = json.loads(subprocess.check_output([*portable, "--prepare-only"], text=True))
    if (verified["catalog_sha256"] != digest or verified["asset_files"] != generated["asset_files"]
            or generated["artwork"] != verified.get("artwork")):
        raise ValueError("Portable import changed the generated catalog or asset set")
    target = Path(verified["snapshot"])
    document = (target / "assets/personal/catalog.json").read_bytes()
    model = json.loads(document)
    film, second, repeat = model["shelves"]["cinema"][0]["items"]
    if (film != repeat or film["type"] != "ott-title" or second.get("media")
            or (film["title"], second["title"]) != ("Кварц — видео", "Маяк — без видео")):
        raise ValueError("Rebuilding personal OTT metadata changed a repeated title or attached the wrong file")
    if len({film["image"], film["cinemaBackdrop"], film["cinemaLogo"]}) != 3:
        raise ValueError("The title's three distinct visual sources became one")
    for field, name in (("cinemaBackdrop", "quartz-scene.png"), ("cinemaLogo", "quartz-logo.png")):
        encoded = target / "assets" / film[field].removeprefix("asset:///")
        with Image.open(encoded) as actual, Image.open(sources / "downloads" / name) as source:
            if actual.size != source.size or actual.convert("RGBA").tobytes() != source.convert("RGBA").tobytes():
                raise ValueError("Movie scene or transparent lettering lost source pixels")
    video = target / "assets" / film["media"].removeprefix("asset:///")
    duration = float(subprocess.check_output(["ffprobe", "-v", "error", "-select_streams", "v:0",
                           "-show_entries", "stream=duration", "-of", "csv=p=0", video], text=True).strip())
    if not 30.9 <= duration <= 31.1 or video.read_bytes() != (sources / "downloads/quartz.mp4").read_bytes():
        raise ValueError("Packaged title does not contain the exact offline video")
    wave = model["musicWave"]
    if (
        len(wave["contextIds"]),
        len(wave["nestedContextIds"]),
        len(wave["contexts"][wave["mainId"]]["introTrackIds"]),
    ) != (6, 4, 3):
        raise ValueError("Personal music kit lost a context or introductory track")
    preview = model["children"]["station:" + wave["mainId"]][0]
    if (
        not preview["reply"]
        or not preview["audioIsPreview"]
        or not preview["artistImage"]
        or not preview["waveCutout"]
    ):
        raise ValueError("Incomplete music presentation in portable catalog")
    first = wave["contexts"][wave["contextIds"][0]]
    for prop in ("shapeAsset", "artworkAsset"):
        if not first[prop].startswith("asset:///personal/assets/"):
            raise ValueError("Music shape or artwork is not a local asset")
        with Image.open(target / "assets" / first[prop].removeprefix("asset:///")) as image:
            if image.format not in ("PNG", "WEBP") or min(image.size) < 1:
                raise ValueError("The Android shape or artwork cannot be decoded")
            if prop == "shapeAsset" and (max(image.size) < 600 or image.convert("RGBA").getextrema()[3][0] != 0):
                raise ValueError("The rendered shape lost its resolution or transparent background")
    subprocess.run([*portable, "--with-tests"], check=True)
    apks = list(target.glob("*.apk"))
    if len(apks) != 1:
        raise ValueError("Expected one verified personal application in the snapshot folder")
    with zipfile.ZipFile(apks[0]) as apk:
        if apk.read("assets/personal/catalog.json") != document:
            raise ValueError("Shipping APK differs from the portable catalog")
        for entry in (target / "assets/personal/assets").iterdir():
            if (
                hashlib.sha256(apk.read("assets/personal/assets/" + entry.name)).hexdigest()
                != entry.stem
            ):
                raise ValueError("APK resource differs from its portable snapshot")
    return {
        "catalog_sha256": digest,
        "asset_files": verified["asset_files"],
        "asset_bytes": verified["asset_bytes"],
        "ott_playable_titles": 1,
        "ott_metadata_only_titles": 1,
        "ott_video_seconds": duration,
        "intro_tracks": 3,
        "main_contexts": 6,
        "nested_contexts": 4,
        "apk_sha256": hashlib.sha256(apks[0].read_bytes()).hexdigest(),
    }


if __name__ == "__main__":
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("--work", type=Path, required=True)
    folder = args.parse_args().work.resolve()
    report = run(folder)
    (folder / "verification.json").write_text(json.dumps(report, indent=2) + "\n")
    print(json.dumps(report))
