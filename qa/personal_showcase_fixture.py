"""Generate two synthetic, distinctly illustrated Bookmate showcase sections for offline QA."""
import argparse
import base64
import io
import json
from pathlib import Path
from PIL import Image, ImageDraw

BASE = "https://api.bookmate.ru"
ROOT = BASE + "/api/v6/showcases/ru/root_navigation"
NAV = BASE + "/api/v5/showcases/ru/fixture/mixed/navigation"
CONTENT = BASE + "/api/v6/showcases/ru/fixture/mixed/content"
SECTIONS = BASE + "/api/v5/showcases/ru/fixture/mixed/sections/"


def create(path, editorial=False):
    records = []
    def add(url, body, mime="application/json"):
        content = {"mimeType": mime}
        if mime == "application/json":
            content["text"] = json.dumps(body, ensure_ascii=False)
        else:
            content.update(encoding="base64", text=base64.b64encode(body).decode("ascii"))
        records.append({"request": {"method": "GET", "url": url},
                        "response": {"status": 200, "content": content}})
    add(ROOT, {"navigation": {"positions": [{"type": "showcase", "title": "Публичные книги",
        "params": {"slug": "fixture", "language": "ru", "content_type": "mixed"}}]}})
    add(NAV, {"navigation": {"positions": []}})
    shelves = []
    for kind, slug, title, shelf, background in (
        ("book", "qa-wave-guide", "Публичная книга «Прилив»", "Печатная витрина", "#237458"),
        ("audiobook", "qa-night-signal", "Публичная аудиокнига «Сигнал»", "Звуковая витрина", "#834937")):
        image_url = "https://covers.example.invalid/" + slug + ".png"
        row = {"uuid": slug, "resource_type": kind, "title": title, "authors_objects": [{"name": "Автор примера"}],
               "narrators": [{"name": "Чтец примера"}] if kind == "audiobook" else [],
               "cover": {"large": image_url}}
        section = {"uuid": "section-" + slug, "slug": slug, "title": shelf,
                   "objects_type": kind, "objects": [row]}
        shelves.append(section)
        add(SECTIONS + slug + "/resources", {"objects": [row], "meta": {"has_more": False}})
        image = Image.new("RGB", (128, 192) if kind == "book" else (144, 144), background)
        graphics = ImageDraw.Draw(image)
        graphics.ellipse((24, 20, 109, 99), fill="#f2ce9e")
        graphics.rectangle((14, 112, 65, 126), fill="#7dacf3")
        out = io.BytesIO()
        image.save(out, format="PNG")
        add(image_url, out.getvalue(), "image/png")
    if editorial:
        # A public entry can legitimately describe a locally owned book or recording.
        # The second print edition deliberately shares its title with the owned one only.
        book={"resource_type":"book","uuid":"qa-print-ledger","title":"Тестовая книга Атлас","publisher_name":"Проверочный издатель",
              "isbn":"9780000000002","pages":128,"cover":{"large":"https://covers.example.invalid/qa-wave-guide.png"}}
        other={**book,"uuid":"qa-other-ledger","isbn":"9780000000003"}
        audio={"resource_type":"audiobook","uuid":"qa-voice-amber","title":"Тестовая аудиокнига Янтарь","narrators":[{"name":"Тестовый чтец"}]}
        promo={"resource_type":"post_v6","uuid":"qa-intro","title":"Интервью с автором","resource":book}
        series={"resource_type":"book_series","uuid":"qa-cycle","title":"Городской цикл"}
        ordered=[promo,series,audio,other,book,book]
        shelves.append({"uuid":"mixed-feature","slug":"mixed-feature","title":"Редакторский выбор","objects_type":"mixed",
                        "all_url":SECTIONS+"mixed-feature/resources","objects":ordered})
        add(SECTIONS+"mixed-feature/resources",{"objects":ordered,"meta":{"next_page":None}})
    add(CONTENT, {"showcase": {"sections": shelves}, "meta": {"has_more": False}})
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps({"log": {"entries": records}}, ensure_ascii=False), encoding="utf-8")


if __name__ == "__main__":
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("--output", required=True, type=Path)
    args.add_argument("--editorial",action="store_true")
    options=args.parse_args()
    create(options.output, options.editorial)
