#!/usr/bin/env python3
"""Generate synthetic, offline-only exports for Android personal-pack end-to-end QA."""
import argparse
import json
import subprocess
from pathlib import Path

from PIL import Image, ImageDraw

OWNER = "70000000000001"
ROOT = Path(__file__).resolve().parents[1]


def create(output):
    output.mkdir(parents=True, exist_ok=True)
    im = Image.new("RGB", (144, 192), "#2f2868")
    art = ImageDraw.Draw(im)
    art.ellipse((17, 21, 118, 122), fill="#f2c991")
    art.polygon([(0, 176), (91, 82), (144, 154), (144, 192), (0, 192)], fill="#2fb294")
    im.save(output / "cover.png")
    # The square artist portrait and the cutout deliberately have distinct alpha masks.
    portrait = Image.new("RGB", (192, 192), "#275c6c")
    face = ImageDraw.Draw(portrait)
    face.ellipse((62, 24, 130, 92), fill="#f3ba75")
    face.ellipse((24, 103, 168, 231), fill="#66d4aa")
    portrait.save(output / "portrait.png")
    cutout = Image.new("RGBA", (192, 192))
    silhouette = ImageDraw.Draw(cutout)
    silhouette.ellipse((69, 15, 124, 70), fill="#fcbb92")
    silhouette.polygon(((60,80),(130,80),(162,174),(121,174),(115,190),(74,190),(68,174),(30,174)),
                       fill="#c64ad1")
    cutout.save(output / "cutout.png")
    (output / "chapter.txt").write_text("Проверочный текст синтетического издания.\n\n" +
        "\n\n".join(f"Абзац {i}. Городская библиотека открыла читальный зал." for i in range(1, 15)) + "\n")
    subprocess.run(["ffmpeg","-hide_banner","-v","error","-nostdin","-y","-f","lavfi","-i",
        "sine=frequency=360:sample_rate=22050:duration=31","-af","volume=0.12","-c:a","aac",
        "-map_metadata","-1","-movflags","+faststart","-threads","1",str(output/"preview.m4a")], check=True)

    video = output / "downloads" / "quartz.mp4"
    video.parent.mkdir(exist_ok=True)
    subprocess.run(["ffmpeg", "-hide_banner", "-v", "error", "-nostdin", "-y", "-f", "lavfi", "-i",
                    "testsrc2=size=160x90:rate=8:duration=31", "-i", str(output / "preview.m4a"),
                    "-c:v", "libx264", "-pix_fmt", "yuv420p", "-crf", "34", "-c:a", "copy",
                    "-map_metadata", "-1", "-movflags", "+faststart", "-threads", "1", str(video)], check=True)
    backdrop = Image.new("RGB", (256, 144), "#193960")
    horizon = ImageDraw.Draw(backdrop)
    horizon.rectangle((0, 108, 255, 143), fill="#2c7685")
    horizon.polygon(((50, 108), (154, 24), (234, 108)), fill="#f2be75")
    backdrop.save(video.parent / "quartz-scene.png")
    logo = Image.new("RGBA", (168, 46))
    letter = ImageDraw.Draw(logo)
    letter.rounded_rectangle((5, 7, 35, 36), radius=5, fill="#eec88a")
    letter.text((49, 17), "QUARTZ", fill="#ffffff")
    logo.save(video.parent / "quartz-logo.png")
    artworks = output / "OTT_files"
    artworks.mkdir(exist_ok=True)
    im.save(artworks / "lighthouse.png")
    def ott_title(short_id, title, cover):
        ident = str(short_id).zfill(32)
        return {"id": "hd-" + ident, "type": "ott-title", "title": title, "image": "OTT_files/" + cover,
                "url": "https://hd.kinopoisk.ru/film/" + ident}
    film = ott_title(101, "Кварц — видео", "not-downloaded.png")
    serial = ott_title(102, "Маяк — без видео", "lighthouse.png")
    slides = "".join(
        f'<div data-slick-index="{i}"><table><tr><td><a href="{item["url"]}">'
        f'<img src="./{item["image"]}" alt="{item["title"]}"></a></td></tr></table></div>'
        for i, item in enumerate([film, serial, film]))
    (output / "OTT.html").write_text(
        f'<div id="results"><h5>GOT /data_v3?uid=p:{OWNER}</h5>'
        '<div class="row"><h2>Проверочное кино</h2></div>'
        f'<div class="row">{slides}</div>'
        '<div class="row"><h2>Пустая кинополка</h2></div><div class="row"></div></div>', encoding="utf-8")
    (output / "media-by-id.json").write_text(json.dumps({"schemaVersion": 1, "ownerUid": OWNER, "items": [
        {"type": film["type"], "id": film["id"], "image": "cover.png", "media": "downloads/quartz.mp4",
         "cinemaBackdrop": "downloads/quartz-scene.png", "cinemaLogo": "downloads/quartz-logo.png"}
    ]}, indent=2) + "\n", encoding="utf-8")
    print_book = {"uuid":"qa-print-ledger","title":"Тестовая книга Атлас","author":"Тестовый автор",
                  "cover":"cover.png","media":"chapter.txt"}
    audiobook = {"uuid":"qa-voice-amber","title":"Тестовая аудиокнига Янтарь",
                 "author":"Тестовый автор","cover":"cover.png","media":"preview.m4a"}
    files = {
        "kinopoisk": {"shelves":[{"title":"Проверочное кино","items":[film,serial,film]},
                                 {"title":"Пустая кинополка","items":[]}]},
        "bookmate": {"books":[{"title":"Проверочное чтение","items":[print_book]}],
                     "audiobooks":[{"title":"Проверочный звук","items":[audiobook]}]},
        "music": {"tracks":[{"id":"qa-tone-first","title":"Первый проверочный трек","preview":"preview.m4a",
                            "artistIds":["qa-artist"],"duration":31,"image":"cover.png"},
                           {"id":"qa-tone-next","title":"Второй проверочный трек","preview":"preview.m4a",
                            "artistIds":["qa-other"],"duration":31},
                           {"id":"qa-tone-cutout","title":"Третий проверочный трек","preview":"preview.m4a",
                            "artistIds":["qa-artist"],"waveBucket":"#F5002D","waveCutout":"cutout.png",
                            "duration":31,"image":"cover.png"}],
                  "artists":[{"id":"qa-artist","title":"Тестовый исполнитель","image":"portrait.png"},
                             {"id":"qa-other","title":"Исполнитель без фото и проверочный камерный оркестр"}],
                  "stations":[{"id":"qa-station-amber","title":"Станция Янтарь","image":"cover.png",
                              "trackIds":["qa-tone-first","qa-tone-next"]},
                             {"id":"qa-station-slate","title":"Станция Сланец",
                              "trackIds":["qa-tone-next","qa-tone-first"]},
                             {"id":"qa-station-cutout","title":"Станция Силуэт",
                              "trackIds":["qa-tone-cutout"]}],
                  "shelves":[{"title":"Проверочные треки","items":["track:qa-tone-next","track:qa-tone-first","track:qa-tone-next"]},
                            {"title":"Проверочные исполнители","items":["artist:qa-artist","artist:qa-other"]}]}}
    for name, value in files.items():
        (output/(name+".json")).write_text(json.dumps({"ownerUid":OWNER, **value}, ensure_ascii=False, indent=2)+"\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=ROOT/"build/qa155/personal-fixture")
    create(parser.parse_args().output)
