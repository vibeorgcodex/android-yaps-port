#!/usr/bin/env python3
"""Drive the real loopback studio in Chromium, using only the synthetic QA owner's data."""
import argparse
import hashlib
import json
import time
from pathlib import Path
import subprocess
import sys
from urllib.parse import urlsplit

from playwright.sync_api import sync_playwright

ROOT = Path(__file__).resolve().parents[1]
UID = "70000000000001"


def until(page, js, arg=None, timeout=30):
    end=time.monotonic()+timeout
    while time.monotonic()<end:
        if page.evaluate(js,arg): return
        page.wait_for_timeout(120)
    raise AssertionError("Timed out waiting for studio state")


def check(work, export, results, apk, chromium, public_books=None):
    work.mkdir(parents=True, exist_ok=True)
    results.mkdir(parents=True, exist_ok=True)
    cmd = [sys.executable, ROOT / "scripts/personal_studio.py", "--folder", export, "--output", work / "output"]
    if public_books: cmd += ["--public-books", public_books]
    process = subprocess.Popen(cmd, stdout=subprocess.PIPE, text=True)
    try:
        process.stdout.readline()
        address = process.stdout.readline().strip()
        if not address.startswith("http://127.0.0.1:"):
            raise RuntimeError("The local studio did not start")
        with sync_playwright() as pw:
            browser = pw.chromium.launch(executable_path=chromium, args=["--disable-dev-shm-usage","--no-sandbox"])
            context = browser.new_context(viewport={"width": 1350, "height": 950}, accept_downloads=True)
            page = context.new_page()
            errors = []
            page.on("pageerror", lambda error: errors.append(type(error).__name__))
            origin = address.split("/#")[0]
            assert context.request.get(origin + "/api/state").status == 401
            page.goto(address)
            until(page,"!document.querySelector('#prepare').disabled")
            assert urlsplit(page.url).fragment == ""
            assert context.request.get(origin + "/api/state").status == 200
            assert context.request.post(origin+"/api/build", data={}, headers={"Origin":"http://example.invalid"}).status == 403
            assert context.request.get(origin+"/download/apk").status == 404
            assert context.request.get(origin+"/media/personal-input.zip").status == 404
            page.get_by_label("UID владельца").fill(UID)
            page.get_by_label("Дополнить метаданные по ID").check()
            page.get_by_label("Лимит запросов к API").fill("0")
            page.get_by_role("button",name="Подготовить каталог").click()
            page.locator(".metric").first.wait_for(timeout=180000)
            data = page.evaluate("fetch('/api/state').then(r=>r.json())")["catalog"]
            assert data["enrichment"] is not None and data["enrichment"].get("requests",0)==0
            artwork = data["artwork"]
            assert 0 < artwork["encoder_output_bytes"] <= artwork["encoder_input_bytes"]
            assert data["items"] > 0 and data["images"] > 0 and data["playable"] > 0, data
            film = page.get_by_role("button",name="Кварц — видео").first
            film.wait_for()
            until(page,"Array.from(document.querySelectorAll('.card img')).some(i=>i.complete&&i.naturalWidth>0)")
            page.screenshot(path=results/"catalog.png")
            film.click()
            video = page.locator("dialog video")
            video.wait_for()
            video.evaluate("v=>v.play()")
            until(page,"document.querySelector('dialog video').currentTime > 0.25")
            seconds = video.evaluate("v=>v.duration")
            assert 30 <= seconds < 32
            page.get_by_role("button",name="Закрыть").click()
            page.get_by_role("button",name="Книги",exact=True).click()
            page.get_by_role("button",name="Тестовая книга Атлас",exact=False).first.click()
            page.get_by_role("button",name="Открыть отрывок").click()
            page.locator("dialog pre").wait_for()
            assert "синтетического издания" in page.locator("dialog pre").inner_text()
            page.get_by_role("button",name="Закрыть").click()
            page.get_by_role("button",name="Главная",exact=True).click()
            picks = page.get_by_label("Добавить полку · Топ-10 за месяц Кинопоиска")
            original = data["digest"]
            choice = next(s for s in data["inventory"] if s["service"]=="cinema" and s["count"] and s["key"] not in data["roles"].get("cinemaTop",[]))
            picks.select_option(choice["key"])
            page.get_by_role("button",name="Сохранить главную").click()
            until(page,"async old=>{let s=await (await fetch('/api/state')).json();return !s.busy&&s.catalog?.digest!==old}",arg=original,timeout=100)
            after = page.evaluate("fetch('/api/state').then(r=>r.json())")["catalog"]
            assert after["roles"]["cinemaTop"] == [choice["key"]]
            page.screenshot(path=results/"home.png",full_page=True)
            page.set_viewport_size({"width":390,"height":844})
            page.get_by_role("button",name="Каталог",exact=True).click()
            assert page.evaluate("document.documentElement.scrollWidth<=innerWidth")
            page.screenshot(path=results/"compact.png",full_page=True)
            page.get_by_role("button",name="Сборка APK",exact=True).click()
            image_sizes = page.get_by_text("Изображения до и после сжатия", exact=False)
            assert image_sizes.is_visible()
            assert [int(s.split("Б")[0].replace("\u00a0","").replace("\u202f","").strip())
                    for s in image_sizes.get_attribute("title").split("→")] == [
                        artwork["encoder_input_bytes"], artwork["encoder_output_bytes"]]
            with page.expect_download() as download:
                page.get_by_role("link",name="Скачать пакет").click()
            package = Path(download.value.path())
            from zipfile import ZipFile
            with ZipFile(package) as archive:
                manifest = json.loads(archive.read("personal/catalog.json"))
                assert manifest["ownerUid"] == UID
                role = next(r for r in manifest["storefront"]["home"] if r["id"]=="cinemaTop")
                assert role["sources"] == [choice["key"]]
            result = {"browser":browser.version,"catalogSha256":after["digest"],"items":data["items"],"covers":data["images"],
                      "playable":data["playable"],"browserVideoSeconds":seconds,"enrichmentRequestBudget":0,
                      "artwork":artwork, "rolesSavedInDownloadedBundle":True,"anonymousStateStatus":401,"foreignOriginStatus":403,
                      "unknownFileStatus":404,"compactCssWidth":390}
            if apk:
                page.get_by_role("button",name="Собрать APK").click()
                page.get_by_role("link",name="Скачать APK").wait_for(timeout=900000)
                with page.expect_download() as download:
                    page.get_by_role("link",name="Скачать APK").click()
                info = page.evaluate("fetch('/api/state').then(r=>r.json())")["files"]["apk"]
                assert page.get_by_text("Размер APK",exact=False).is_visible()
                with Path(download.value.path()).open("rb") as file:
                    assert hashlib.file_digest(file,"sha256").hexdigest() == info["sha256"]
                result.update(apkSha256=info["sha256"],apkBytes=info["size"])
            assert not errors, errors
            browser.close()
            (results/"browser.json").write_text(json.dumps(result,indent=2)+"\n")
    finally:
        process.terminate()
        process.wait(timeout=20)


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--work",type=Path,required=True)
    parser.add_argument("--fixture",type=Path,required=True,help="synthetic exports made by qa/create-personal-fixture.py")
    parser.add_argument("--results",type=Path,required=True)
    parser.add_argument("--chromium",default="/usr/bin/chromium")
    parser.add_argument("--public-books",type=Path)
    parser.add_argument("--build-apk",action="store_true")
    args=parser.parse_args()
    check(args.work.resolve(),args.fixture.resolve(),args.results.resolve(),args.build_apk,args.chromium,args.public_books.resolve() if args.public_books else None)
