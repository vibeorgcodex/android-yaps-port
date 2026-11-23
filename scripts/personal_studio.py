#!/usr/bin/env python3
"""Run a private local operator UI for owner-bound exports and verified Android builds."""
import argparse
from contextlib import suppress
import hashlib
from http.cookies import SimpleCookie
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import mimetypes
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import tempfile
import threading
from urllib.parse import parse_qs, urlsplit

from personal_android_environment import build_environment
from personal_capture_inputs import NORMALIZED, RAW_NAMES, resolve_captures

ROOT = Path(__file__).resolve().parents[1]
STATIC = ROOT / "scripts/personal_studio_assets"
UID = re.compile(r"[0-9]{1,20}", re.ASCII)
ASSET = re.compile(r"asset:///personal/assets/([a-f0-9]{64}\.[a-z0-9]{1,6})")
from personal_storefront import ROLES as ROLE_TITLES

LABELS = {"cinema": "Кинопоиск", "books": "Книги", "audiobooks": "Аудиокниги", "music": "Музыка",
          "publicBooks": "Публичные витрины"}
PROVIDERS = {"cinema": "kinopoisk", "books": "bookmate", "audiobooks": "bookmate", "music": "music"}
MUSIC_INPUTS = ("music.json", "music/export.json", "music/content-pack.json", "music/music-users.json",
                "content-pack.json", "music-users.json")


def asset_url(ref):
    match = ASSET.fullmatch(ref) if isinstance(ref, str) else None
    return "/media/" + match[1] if match else ""


def fixed_snapshot(path):
    return path.is_file() and path.suffix.lower() == ".zip" or any(
        (path / target).is_file() for target in ("personal/catalog.json", "assets/personal/catalog.json"))


def sources(folder, uid, public_books, collectors=()):
    portable = fixed_snapshot(folder)
    result = {}
    for key, label in LABELS.items():
        provider = PROVIDERS.get(key)
        if not provider:
            file = public_books is not None or (folder / "public_books/catalog.json").is_file()
            configured = False
        else:
            patterns = list(MUSIC_INPUTS) if provider == "music" else [
                *NORMALIZED[provider], *RAW_NAMES[provider].values(),
                *(provider + "/" + n for n in RAW_NAMES[provider].values())]
            if provider == "music" and uid:
                patterns += [f"personalized-music-{uid}/content-pack.json", f"music/personalized-music-{uid}/content-pack.json"]
            file = any((folder / entry).is_file() for entry in patterns)
            configured = provider in collectors or bool(os.environ.get("YAPS_" + provider.upper() + "_EXPORT"))
        result[key] = {"label": label, "state": "file" if file else "configured" if configured else "snapshot" if portable else "absent"}
    return result


def diagnostic(stderr):
    reason = stderr.lower()
    if "uid" in reason or "different owner" in reason or "mismatched owner" in reason:
        return "Проверьте UID. Выгрузка должна принадлежать выбранному аккаунту."
    if "не пот" in reason or "no export" in reason or "нет экспорта" in reason:
        return "Добавьте выгрузку в исходную папку или настройте доступ к сервису на этом компьютере."
    if "android sdk" in reason or "jdk" in reason or "gradle" in reason:
        return "Для сборки настройте Android SDK 36 и JDK 21 или запустите студию в Linux x86_64."
    if "collector" in reason:
        return "Локальный сборщик источника не завершился. Проверьте его конфигурацию и авторизацию на этом компьютере."
    if "401" in reason or "403" in reason or "endpoint unavailable" in reason:
        return "Источник недоступен. Проверьте доступ владельца или сохраните выгрузку локально."
    if "sha-256" in reason or "sha256" in reason:
        return "Контрольная сумма файла отличается от указанной владельцем."
    if "missing" in reason or "unavailable" in reason or "incomplete" in reason or "непол" in reason:
        return "Часть файлов недоступна. Обновите выгрузку или разрешите подготовку с пропусками."
    if "multiple" in reason or "both a raw capture" in reason:
        return "В папке несколько вариантов одной выдачи. Оставьте один источник для этого сервиса."
    if "storefront" in reason or "role" in reason:
        return "Проверьте выбранные полки для главной. Связи должны вести к существующим разделам этого каталога."
    return "Операция не завершилась. Проверьте формат исходных файлов, доступность сервисов и среду сборки."


class ClientIssue(ValueError):
    pass


class Studio:
    def __init__(self, folder, output, uid="", public_books=None, enrich_metadata=False, enrichment_budget=32):
        self.folder, self.output, self.public_books = folder, output, public_books
        self.enrichment_defaults = {"enabled": enrich_metadata, "budget": enrichment_budget}
        from personal_sources import collector_config
        self.collectors = set(collector_config())
        self.lock = threading.Lock()
        self.state = {"uid": uid, "phase": "idle", "busy": False, "error": "", "catalog": None, "files": {}}
        self.snapshot = None
        self.rows = []
        self.children = {}
        self.files = {}
        self.images = set()

    def input_for(self, uid):
        if uid and UID.fullmatch(uid) and self.folder.is_dir():
            owned = self.folder / uid
            if owned.is_dir() and not owned.is_symlink():
                return owned
        return self.folder

    def describe(self):
        with self.lock:
            uid = self.state["uid"]
            return {**self.state, "sources": sources(self.input_for(uid), uid, self.public_books, self.collectors),
                    "roleTitles": ROLE_TITLES, "portableInput": fixed_snapshot(self.input_for(uid)),
                    "enrichmentDefaults": self.enrichment_defaults}

    def start(self, action, request):
        fields = {"prepare": {"uid", "allowMissing", "enrichMetadata", "enrichmentBudget"},
                  "build": {"uid", "digest"}, "roles": {"uid", "digest", "roles"}}
        if not set(request) <= fields[action]:
            raise ClientIssue("В запросе есть неподдерживаемые настройки.")
        if action == "prepare":
            budget = request.get("enrichmentBudget", 32)
            if type(budget) is not int or budget < 0 or any(type(request[k]) is not bool
                    for k in ("allowMissing", "enrichMetadata") if k in request):
                raise ClientIssue("Укажите неотрицательный целый лимит запросов.")
        uid = request.get("uid")
        if not isinstance(uid, str) or not UID.fullmatch(uid):
            raise ClientIssue("Введите UID, от 1 до 20 цифр.")
        with self.lock:
            if self.state["busy"]:
                raise ClientIssue("Дождитесь текущей операции.")
            if action != "prepare" and (not self.snapshot or self.state["uid"] != uid
                    or self.state["catalog"]["digest"] != request.get("digest")):
                raise ClientIssue("Подготовьте каталог для этого UID и обновите страницу.")
            if action == "roles":
                roles = request.get("roles")
                if not isinstance(roles, dict) or not roles or roles.keys() - ROLE_TITLES.keys():
                    raise ClientIssue("Выберите роль и полку.")
                known = {e["key"] for e in self.state["catalog"]["inventory"]}
                for picks in roles.values():
                    if not isinstance(picks, list) or len(picks) > len(known) or any(
                            not isinstance(key, str) or key not in known for key in picks) or len(picks) != len(set(picks)):
                        raise ClientIssue("Выберите существующую полку из списка.")
            if action == "prepare":
                self.snapshot, self.files, self.images, self.rows, self.children = None, {}, set(), [], {}
                self.state.update(uid=uid, catalog=None, files={})
            self.state.update(phase=action, busy=True, error="")
        threading.Thread(target=self.worker, args=(action, request), daemon=True).start()

    def worker(self, action, request):
        uid = request["uid"]
        try:
            account = self.output / hashlib.sha256(uid.encode()).hexdigest()[:16]
            account.mkdir(parents=True, exist_ok=True, mode=0o700)
            env = build_environment(ROOT, os.environ) if action == "build" else dict(os.environ)
            folder = self.input_for(uid) if action == "prepare" else self.snapshot / "assets"
            args = [sys.executable, ROOT / "scripts/build-personal.py", "--uid", uid, "--folder", folder, "--output", account]
            with tempfile.TemporaryDirectory(prefix="studio-", dir=account) as work:
                captured = None
                if fixed_snapshot(folder):
                    env.pop("YAPS_COLLECTOR_CONFIG", None)
                    for key in PROVIDERS.values():
                        env.pop("YAPS_" + key.upper() + "_EXPORT", None)
                elif action == "prepare":
                    overrides, captured = resolve_captures(ROOT, sys.executable, folder, Path(work), account, uid,
                                                          request.get("allowMissing") is True)
                    args += overrides
                    if request.get("enrichMetadata") is True:
                        args += ["--enrich-metadata", "--enrichment-budget", str(request.get("enrichmentBudget", 32))]
                    if request.get("allowMissing") is True:
                        args.append("--allow-missing-media")
                if self.public_books and action == "prepare":
                    args += ["--public-books", self.public_books]
                if action == "roles":
                    sidecar = Path(work) / "storefront.json"
                    sidecar.write_text(json.dumps({"schemaVersion": 1, "ownerUid": uid, "roles": request["roles"]}))
                    args += ["--storefront", sidecar]
                if action != "build":
                    args.append("--prepare-only")
                result = subprocess.run(args, cwd=ROOT, env=env, text=True, capture_output=True)
                if result.returncode:
                    raise ClientIssue(diagnostic(result.stderr))
                _, sep, tail = result.stdout.rpartition("\n{")
                report = json.loads("{" + tail if sep else result.stdout)
                snapshot = Path(report["snapshot"]).resolve(strict=True)
                if snapshot.parent != account or snapshot.name != report["catalog_sha256"]:
                    raise ClientIssue("Не удалось проверить результат подготовки.")
                if action == "build":
                    apk = Path(report["apk"]).resolve(strict=True)
                    if apk.parent != snapshot or apk.suffix != ".apk":
                        raise ClientIssue("Не удалось проверить APK.")
                    with apk.open("rb") as stream:
                        if hashlib.file_digest(stream, "sha256").hexdigest() != report["apk_sha256"]:
                            raise ClientIssue("Контрольная сумма APK изменилась.")
                    with self.lock:
                        self.files["apk"] = apk
                        self.state["files"] = {**self.state["files"], "apk": {"size": apk.stat().st_size, "sha256": report["apk_sha256"]}}
                else:
                    from personal_snapshot import create_bundle
                    bundle = create_bundle(snapshot / "assets", snapshot / "personal-input.zip", uid)
                    view, rows, children, images = self.model(snapshot, report)
                    if captured:
                        view["capture"] = {"counts": captured.get("counts", {}), "missing": captured.get("servicesWithoutAcceptedResponses", [])}
                    with self.lock:
                        if action == "roles" and self.state["catalog"]:
                            prior = self.state["catalog"]
                            for k in ("sources", "capture", "enrichment", "artwork"):
                                if k in prior: view[k] = prior[k]
                        self.snapshot, self.rows, self.children, self.images = snapshot, rows, children, images
                        self.files = {"zip": bundle}
                        self.state.update(catalog=view, files={"zip": {"size": bundle.stat().st_size}})
                with self.lock:
                    self.state.update(phase="ready", busy=False, error="")
        except Exception as error:
            message = str(error) if isinstance(error, ClientIssue) else diagnostic(str(error))
            with self.lock:
                self.state.update(phase="error", busy=False, error=message)

    def model(self, snapshot, report):
        catalog = json.loads((snapshot / "assets/personal/catalog.json").read_bytes())
        from personal_storefront import DOMAINS, inventory, sheet_table
        role_inventory = inventory(catalog)
        table = sheet_table(catalog)
        for shelf in role_inventory:
            shelf["eligibleRoles"] = [role for role, services in DOMAINS.items() if shelf["service"] in services and
                                     (shelf["service"] != "publicBooks" or role in table[shelf["key"]]["roles"])]
        by_service = {key: list(rows) for key, rows in catalog["shelves"].items()}
        public = catalog.get("publicBookShowcase", {})
        public_items = {v["type"] + ":" + v["id"]: v for v in public.get("items", [])}
        by_service["publicBooks"] = [{"title": row["title"], "items": [public_items[k] for k in row["items"]]}
                                    for row in public.get("shelves", [])]
        lists, rows, children = [], [], catalog.get("children", {})
        for service in LABELS:
            for row in by_service.get(service, []):
                lists.append({"index": len(rows), "service": service, "title": row["title"], "count": len(row["items"])})
                rows.append(row["items"])
        all_items = {}
        images = set()
        for group in [*rows, catalog.get("stations", []), *children.values()]:
            for item in group:
                all_items[item["type"], item["id"]] = item
                for field in ("image", "artistImage", "media", "textAsset", "cinemaLogo", "cinemaBackdrop", "waveCutout"):
                    path = asset_url(item.get(field))
                    if path:
                        images.add(path.rpartition("/")[2])
        storefront = catalog.get("storefront", {})
        home = {row["id"]: row for row in storefront.get("home", [])}
        role_keys = {key: row["sources"] for key, row in home.items()}
        previews = {}
        for key, refs in [("mix", storefront.get("mix", [])), ("recently", storefront.get("recently", [])),
                          *((role, row["items"]) for role, row in home.items())]:
            playable = [all_items[r["type"], r["id"]] for r in refs if (r["type"], r["id"]) in all_items]
            if playable:
                previews[key] = {"index": len(rows), "count": len(playable)}
                rows.append(playable)
        view = {"digest": report["catalog_sha256"], "shelves": lists, "inventory": role_inventory,
                "sources": report.get("sources", []), "roles": role_keys, "previews": previews,
                "omissions": {entry["id"]: entry["reason"] for entry in storefront.get("omissions", [])},
                "missing": catalog.get("availability", {}).get("missingMedia", {}),
                "stations": len(catalog.get("stations", [])), "items": len(all_items),
                "images": sum(bool(asset_url(i.get("image"))) for i in all_items.values()),
                "playable": sum(bool(asset_url(i.get("media")) or asset_url(i.get("textAsset"))) for i in all_items.values()),
                "bytes": report["asset_bytes"], "enrichment": report.get("enrichment")}
        artwork = report.get("artwork") or catalog.get("artwork") or {}
        counts = ("unique_inputs", "optimized", "encoder_input_bytes", "encoder_output_bytes")
        if all(type(artwork.get(key)) is int and artwork[key] >= 0 for key in counts) and artwork["unique_inputs"]:
            view["artwork"] = {key: artwork[key] for key in counts}
        return view, rows, children, images

    def shelf(self, query):
        try:
            offset = int(query.get("offset", ["0"])[0])
            with self.lock:
                if self.snapshot is None or offset < 0:
                    raise ValueError()
                if "child" in query:
                    group = self.children[query["child"][0]]
                else:
                    index = int(query["index"][0])
                    if index < 0: raise ValueError()
                    group = self.rows[index]
                items = []
                for item in group[offset:offset + 12]:
                    key = item["type"] + ":" + item["id"]
                    items.append({"title": item["title"], "kind": item["type"], "subtitle": item.get("subtitle", ""),
                                  "image": asset_url(item.get("image")), "media": asset_url(item.get("media") or item.get("textAsset")),
                                  "description": item.get("description", "")[:3500], "album": item.get("albumTitle",""),
                                  "backdrop": asset_url(item.get("cinemaBackdrop")), "logo": asset_url(item.get("cinemaLogo")),
                                  "portrait": asset_url(item.get("artistImage")), "cutout": asset_url(item.get("waveCutout")),
                                  "preview": item.get("audioIsPreview"), "duration": item.get("durationSeconds", item.get("duration", 0)),
                                  "key": key, "childCount": len(self.children.get(key, []))})
                return {"items": items, "total": len(group)}
        except (KeyError, ValueError, IndexError):
            raise ClientIssue("Полка недоступна.") from None

    def file(self, route):
        with self.lock:
            if route.startswith("/download/"):
                return self.files.get(route[10:])
            name = route.removeprefix("/media/")
            if self.snapshot and name in self.images:
                return self.snapshot / "assets/personal/assets" / name
        return None


class StudioServer(ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, port, studio):
        self.studio = studio
        self.ticket = secrets.token_urlsafe(32)
        self.session = secrets.token_urlsafe(32)
        self.ticket_lock = threading.Lock()
        super().__init__(("127.0.0.1", port), Handler)
        self.hostport = "127.0.0.1:" + str(self.server_port)
        self.cookie = "proto_studio_" + str(self.server_port)


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def finish_headers(self):
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("X-Frame-Options", "DENY")
        self.send_header("Content-Security-Policy", "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self'; "
                         "font-src 'self'; media-src 'self'; connect-src 'self'; frame-ancestors 'none'; object-src 'none'; base-uri 'none'")
        self.end_headers()

    def reply(self, status, payload):
        body = json.dumps(payload, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.finish_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def allowed(self, private=True):
        if self.headers.get("Host") != self.server.hostport:
            self.reply(403, {"error": "Недопустимый адрес студии."})
            return False
        cookies = SimpleCookie()
        with suppress(Exception):
            cookies.load(self.headers.get("Cookie", ""))
        credential = cookies.get(self.server.cookie)
        if private and (not credential or not secrets.compare_digest(credential.value, self.server.session)):
            self.reply(401, {"error": "Откройте ссылку для этого сеанса из терминала."})
            return False
        return True

    def do_POST(self):
        route = urlsplit(self.path).path
        if not self.allowed(private=route != "/session"):
            return
        if self.headers.get("Origin") != "http://" + self.server.hostport:
            return self.reply(403, {"error": "Недопустимый источник запроса."})
        if route == "/session":
            with self.server.ticket_lock:
                token = self.headers.get("Authorization", "")
                if not self.server.ticket or not secrets.compare_digest(token, "Bearer " + self.server.ticket):
                    return self.reply(401, {"error": "Ссылка недействительна. Откройте студию из терминала."})
                self.server.ticket = None
            self.send_response(204)
            self.send_header("Set-Cookie", f"{self.server.cookie}={self.server.session}; HttpOnly; Path=/; SameSite=Strict")
            self.send_header("Content-Length", "0")
            self.finish_headers()
            return
        if route not in ("/api/prepare", "/api/roles", "/api/build"):
            return self.reply(404, {"error": "Неизвестное действие."})
        try:
            size = int(self.headers.get("Content-Length", "0"))
            if size <= 0 or size > 64 * 1024 or self.headers.get_content_type() != "application/json":
                raise ClientIssue("Нужен JSON-запрос.")
            args = json.loads(self.rfile.read(size))
            if not isinstance(args, dict):
                raise ClientIssue("Неверный формат запроса.")
            self.server.studio.start(route.rpartition("/")[2], args)
        except ClientIssue as issue:
            return self.reply(409, {"error": str(issue)})
        except (UnicodeError, ValueError):
            return self.reply(400, {"error": "Неверный формат запроса."})
        self.reply(202, {"accepted": True})

    def do_HEAD(self):
        self.do_GET()

    def do_GET(self):
        uri = urlsplit(self.path)
        static = {"/": STATIC / "index.html", "/ui/studio.css": STATIC / "studio.css", "/ui/studio.js": STATIC / "studio.js"}
        fonts = ROOT / "app/src/main/assets/ios_visual/fonts"
        for name in ("ys_text_medium", "ys_display_bold"):
            static["/ui/" + name + ".ttf"] = fonts / (name + ".ttf")
        if not self.allowed(private=uri.path not in static):
            return
        if uri.path == "/api/state":
            return self.reply(200, self.server.studio.describe())
        if uri.path == "/api/shelf":
            try:
                return self.reply(200, self.server.studio.shelf(parse_qs(uri.query)))
            except ClientIssue as issue:
                return self.reply(404, {"error": str(issue)})
        path = static.get(uri.path)
        if path is None:
            path = self.server.studio.file(uri.path) if uri.path.startswith(("/media/", "/download/")) else None
        if not path or not path.is_file():
            return self.reply(404, {"error": "Файл недоступен."})
        with path.open("rb") as file:
            size = os.fstat(file.fileno()).st_size
            start, stop = 0, size - 1
            ranges = self.headers.get("Range", "")
            if ranges:
                bounds = re.fullmatch(r"bytes=(\d{0,20})-(\d{0,20})", ranges)
                if not bounds or not any(bounds.groups()):
                    return self.reply(416, {"error": "Недопустимый диапазон."})
                if bounds[1]:
                    start = int(bounds[1])
                    stop = min(int(bounds[2]), stop) if bounds[2] else stop
                else:
                    start = max(0, size - int(bounds[2]))
                if not 0 <= start <= stop:
                    return self.reply(416, {"error": "Недопустимый диапазон."})
            self.send_response(206 if ranges else 200)
            if ranges:
                self.send_header("Content-Range", f"bytes {start}-{stop}/{size}")
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Type", mimetypes.guess_type(path.name)[0] or "application/octet-stream")
            self.send_header("Content-Length", str(max(0, stop-start+1)))
            if uri.path.startswith("/download/"):
                self.send_header("Content-Disposition", f'attachment; filename="{path.name}"')
            self.finish_headers()
            if self.command == "HEAD":
                return
            file.seek(start)
            left = stop-start+1
            with suppress(BrokenPipeError, ConnectionResetError):
                while left > 0 and (data := file.read(min(128 * 1024, left))):
                    self.wfile.write(data)
                    left -= len(data)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--folder", type=Path, default=Path.cwd(), help="owner exports, folder of UID-labelled subfolders, or portable snapshot")
    parser.add_argument("--output", type=Path, required=True, help="private build directory")
    parser.add_argument("--uid", default="", help="optional initial UID")
    parser.add_argument("--public-books", type=Path)
    parser.add_argument("--enrich-metadata", action="store_true", help="initially select optional public metadata for raw sources")
    parser.add_argument("--enrichment-budget", type=int, default=32)
    parser.add_argument("--port", type=int, default=0)
    args = parser.parse_args()
    if args.uid and not UID.fullmatch(args.uid) or not 0 <= args.port <= 65535 or args.enrichment_budget < 0:
        parser.error("expected a numeric UID and a valid loopback port")
    os.umask(0o077)
    output = args.output.resolve()
    if output.is_relative_to(ROOT) and not output.is_relative_to(ROOT / "build"):
        parser.error("Use build/ for private studio output inside this repository")
    output.mkdir(mode=0o700, exist_ok=True, parents=True)
    studio = Studio(args.folder.resolve(strict=True), output, args.uid,
                    args.public_books.resolve(strict=True) if args.public_books else None,
                    args.enrich_metadata, args.enrichment_budget)
    with StudioServer(args.port, studio) as server:
        print("Откройте в браузере на этом компьютере", flush=True)
        print(f"http://{server.hostport}/#{server.ticket}", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()
