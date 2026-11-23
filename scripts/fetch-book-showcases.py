#!/usr/bin/env python3
"""Save reachable, anonymous Russian Bookmate showcases and report gaps in the observed pagination."""
import argparse
import base64
from collections import Counter, deque
from datetime import datetime, timezone
from email.utils import parsedate_to_datetime
import hashlib
import json
from pathlib import Path
import re
import sys
import tempfile
import time
from urllib.error import HTTPError, URLError
from urllib.parse import parse_qsl, urljoin, urlsplit
from urllib.request import build_opener, HTTPRedirectHandler, Request

ORIGIN = "https://api.bookmate.ru"
TOKEN = r"[a-zA-Z0-9][a-zA-Z0-9_.-]{0,159}"
ROUTE = re.compile(rf"/api/v[56]/showcases/ru/(?:root_navigation|{TOKEN}/{TOKEN}/(?:navigation|content|sections/{TOKEN}(?:/resources)?))$")
ROOT_ROUTE = "/api/v6/showcases/ru/root_navigation"
MAX_BODY = 48 * 1024 * 1024
ARRAY_TYPES = {"books": "book", "audiobooks": "audiobook", "comics": "comic", "comicbooks": "comicbook",
               "bookshelves": "bookshelf", "series": "series", "authors": "author", "posts": "post_v6"}
KNOWN = set(ARRAY_TYPES.values()) | {"shelf", "collection", "serial", "podcast", "podcast_episode", "book_series", "publisher"}
CURSORS = {"sections": ("next_section_id", "next_cursor", "next_page"),
           "resources": ("next_resource_id", "next_object_id", "next_cursor", "next_page")}
# Query names can come only from a link returned by the API or an actual captured public client request.
PRIVATE_PARAM = re.compile(r"auth|cookie|secret|signature|session|token|uid|login|user|passport|ticket|credential|apikey|api_key", re.I)


def now():
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


def write(path, data):
    with tempfile.NamedTemporaryFile("w", dir=path.parent, encoding="utf-8", delete=False) as file:
        json.dump(data, file, ensure_ascii=False, indent=2)
        file.write("\n")
        tmp = Path(file.name)
    tmp.replace(path)


def safe_url(ref, *, route=None):
    if not isinstance(ref, str) or not ref or any(ord(c) < 32 for c in ref) or "\\" in ref:
        return None
    try:
        parts = urlsplit(urljoin(ORIGIN + "/", ref))
    except ValueError:
        return None
    if (parts.scheme != "https" or parts.netloc != "api.bookmate.ru" or parts.fragment
            or not ROUTE.fullmatch(parts.path) or (route and parts.path != route)):
        return None
    if parts.query:
        params = parse_qsl(parts.query, keep_blank_values=True)
        if (not params or len(params) != len(dict(params)) or any(PRIVATE_PARAM.search(k)
                or not re.fullmatch(r"[A-Za-z_][A-Za-z_0-9]{0,40}", k)
                or not re.fullmatch(r"[A-Za-z0-9_.:-]{1,128}", v) for k, v in params)):
            return None
    return parts.geturl()


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class Failure(Exception):
    def __init__(self, reason, status=None, retry_after=None):
        super().__init__(reason)
        self.reason, self.status, self.retry_after = reason, status, retry_after


def request(url):
    try:
        with build_opener(NoRedirect).open(Request(url, headers={"Accept": "application/json"}), timeout=25) as response:
            body = response.read(MAX_BODY + 1)
            if len(body) > MAX_BODY:
                raise Failure("response_size_limit", response.status)
            return response.status, body
    except HTTPError as error:
        raise Failure("http_error", error.code, error.headers.get("Retry-After")) from None
    except (OSError, URLError) as error:
        reason = "proxy_connect_denied" if "tunnel connection failed: 403" in str(error).lower() else "transport_unavailable"
        raise Failure(reason) from None


def retry_delay(status, header):
    if status not in (429, 500, 502, 503, 504):
        return None
    if not header:
        return 1
    try:
        delay = int(header) if header.isdigit() else (parsedate_to_datetime(header) - datetime.now(timezone.utc)).total_seconds()
        return max(0, delay) if delay <= 30 else None
    except (TypeError, ValueError, OverflowError):
        return None


class Fetcher:
    def __init__(self, out, limit, offline, har=None, transport=request):
        self.out, self.limit, self.offline, self.transport = out, limit, offline, transport
        self.raw = out / "raw"
        self.raw.mkdir(exist_ok=True, parents=True)
        self.requests = []
        self.loaded = {}
        self.captured = {}
        self.capture_errors = {}
        self.capture_times = {}
        self.cached = {}
        self.attempts = 0
        self.progress = out / ".requests-in-progress.jsonl"
        path = out / "requests.json"
        previous = []
        if path.is_file():
            previous = json.loads(path.read_text())
        if self.progress.is_file():
            with self.progress.open(encoding="utf-8") as lines:
                for line in lines:
                    if line.endswith("\n"):
                        previous.append(json.loads(line))
        for record in previous:
            url = safe_url(record.get("url"))
            if url and record.get("status") == 200 and record.get("raw") == self.relative_path(url):
                self.cached[url] = record
        if har:
            self.read_har(har)

    @staticmethod
    def relative_path(url):
        return "raw/" + hashlib.sha256(url.encode()).hexdigest() + ".json"

    def read_har(self, path):
        entries = json.loads(path.read_text(encoding="utf-8-sig"))["log"]["entries"]
        for entry in entries:
            req, resp = entry.get("request", {}), entry.get("response", {})
            url = safe_url(req.get("url"))
            if not url or req.get("method") != "GET" or req.get("cookies"):
                continue
            names = [str(h.get("name", "")).lower() for h in req.get("headers", [])]
            if any(name in ("cookie", "authorization", "proxy-authorization")
                   or name.startswith("x-") and PRIVATE_PARAM.search(name) for name in names):
                continue
            if resp.get("status") != 200:
                self.capture_errors[url] = Failure("http_error", resp.get("status"))
                continue
            content = resp.get("content", {})
            raw = content.get("text")
            if not isinstance(raw, str) or not raw or len(raw) > MAX_BODY * 1.4:
                self.capture_errors[url] = Failure("capture_body_unavailable", 200)
                continue
            if content.get("encoding") not in (None, "", "base64"):
                continue
            try:
                raw = base64.b64decode(raw, validate=True) if content.get("encoding") == "base64" else raw.encode()
                if len(raw) > MAX_BODY or not isinstance(json.loads(raw), dict):
                    continue
            except (ValueError, UnicodeError):
                continue
            if url in self.captured and self.captured[url] != raw:
                raise ValueError("The capture contains conflicting bodies for the same showcase URL. Use one session.")
            self.captured[url] = raw
            stamp = entry.get("startedDateTime")
            if isinstance(stamp, str):
                try:
                    self.capture_times[url] = datetime.fromisoformat(stamp).isoformat(timespec="seconds")
                except ValueError:
                    pass

    def get(self, url):
        if url in self.loaded:
            result = self.loaded[url]
            if isinstance(result, Failure):
                raise result
            return result
        if not safe_url(url):
            raise Failure("unsupported_route")
        record = {"url": url, "at": now(), "bytes": 0, "status": None}
        self.requests.append(record)
        path = self.out / self.relative_path(url)
        try:
            if url in self.captured:
                raw = self.captured[url]
                record["source"] = "anonymous_capture"
                record["acquiredAt"] = self.capture_times.get(url)
            elif url in self.cached and path.is_file() and not path.is_symlink():
                raw = path.read_bytes()
                if hashlib.sha256(raw).hexdigest() != self.cached[url].get("sha256"):
                    raise Failure("invalid_cached_response")
                record["source"] = "cache"
                record["acquiredAt"] = self.cached[url].get("acquiredAt", self.cached[url].get("at"))
            elif self.offline:
                if url in self.capture_errors:
                    record["source"] = "anonymous_capture"
                    raise self.capture_errors[url]
                raise Failure("not_in_capture")
            else:
                record["source"] = "api"
                record["acquiredAt"] = record["at"]
                for attempt in range(2):
                    if self.attempts >= self.limit:
                        raise Failure("request_limit")
                    self.attempts += 1
                    record["attempts"] = attempt + 1
                    try:
                        status, raw = self.transport(url)
                        if status != 200:
                            raise Failure("http_error", status)
                        break
                    except Failure as e:
                        delay = retry_delay(e.status, e.retry_after)
                        if attempt or delay is None:
                            raise
                        time.sleep(delay)
            record.update(status=200, bytes=len(raw))
            try:
                obj = json.loads(raw)
                if not isinstance(obj, dict):
                    raise ValueError()
            except (ValueError, UnicodeError):
                raise Failure("response_is_not_json_object", 200) from None
            if record["source"] != "cache":
                with tempfile.NamedTemporaryFile(dir=self.raw, delete=False) as handle:
                    handle.write(raw)
                    name = Path(handle.name)
                name.replace(path)
            record.update(raw=self.relative_path(url), sha256=hashlib.sha256(raw).hexdigest())
            self.loaded[url] = obj
            # Keep the request-to-file mapping usable if an online run is interrupted.
            self.cached[url] = record
            if record["source"] != "cache":
                with self.progress.open("a", encoding="utf-8") as journal:
                    journal.write(json.dumps(record) + "\n")
            return obj
        except Failure as failure:
            record.update(error=failure.reason, status=failure.status)
            self.loaded[url] = failure
            raise


def names(value):
    if isinstance(value, str):
        return [value] if value else []
    if isinstance(value, list):
        return [s for item in value if (s := item if isinstance(item, str) else
                (item.get("name") or item.get("title")) if isinstance(item, dict) else None) and isinstance(s, str)]
    return []


def cover_of(raw):
    cover = raw.get("cover")
    if isinstance(cover, dict):
        cover = cover.get("large") or cover.get("small")
    if isinstance(cover, dict):
        cover = cover.get("url")
    if isinstance(cover, str) and cover.startswith("//"):
        cover = "https:" + cover
    return cover if isinstance(cover, str) and urlsplit(cover).scheme in ("https", "http") else None


def identifier(value):
    return str(value) if isinstance(value, (str, int)) and not isinstance(value, bool) and str(value) else None


class Crawl:
    def __init__(self, fetch):
        self.fetch = fetch
        self.nodes, self.edges, self.shows, self.sections, self.resources = {}, [], [], [], {}
        self.reasons, self.unknown = set(), Counter()
        self.errors, self.cursors, self.verified, self.differences = [], [], [], []
        self.counts = Counter()
        self.started = now()

    def problem(self, reason, url):
        self.reasons.add(reason)
        self.errors.append({"reason": reason, "url": url})

    def load(self, url):
        try:
            return self.fetch.get(url)
        except Failure as e:
            self.problem(e.reason, url)
            return None

    def nav(self, doc, parent, queue, url):
        positions = doc.get("navigation", {}).get("positions") if isinstance(doc.get("navigation"), dict) else None
        if not isinstance(positions, list):
            self.problem("navigation_structure_unrecognized", url)
            return
        if parent is None:
            self.counts["rootPositions"] = len(positions)
        for pos in positions:
            if not isinstance(pos, dict):
                self.problem("navigation_structure_unrecognized", url)
                continue
            key = None
            if pos.get("type") == "showcase":
                p = pos.get("params")
                if isinstance(p, dict) and p.get("language") != "ru" and p.get("language"):
                    continue
                if isinstance(p, dict) and p.get("language") == "ru" and all(
                        isinstance(p.get(k), str) and re.fullmatch(TOKEN, p[k]) for k in ("slug", "content_type")):
                    key = ("ru", p["slug"], p["content_type"])
                    if key not in self.nodes:
                        self.nodes[key] = {"showcase": key, "title": pos.get("title")}
                        queue.append(key)
                else:
                    self.problem("navigation_structure_unrecognized", url)
            else:
                self.unknown["navigation:" + str(pos.get("type"))] += 1
            self.edges.append({"parent": parent, "child": key, "position": pos})

    def resource(self, entry, default=None):
        if not isinstance(entry, dict):
            self.unknown["non_object"] += 1
            return {"type": None, "uuid": None}
        kind = entry.get("object_type") or entry.get("type") or entry.get("resource_type") or default
        if not isinstance(kind, str) or not kind:
            kind = next((k for k in entry if k in KNOWN and isinstance(entry[k], dict)), None)
        wrapper = entry
        for name in ("object", kind, "resource"):
            child = entry.get(name)
            if isinstance(child, dict) and (name != "resource" or not entry.get("uuid")):
                wrapper = child
                break
        uid = identifier(wrapper.get("uuid") or entry.get("uuid"))
        if kind not in KNOWN or not uid:
            self.unknown["resource:" + str(kind)] += 1
        ref = {"type": kind, "uuid": uid}
        if not kind or not uid:
            self.reasons.add("resource_identity_unresolved")
            return ref
        key = (kind, uid)
        if key not in self.resources:
            record = {**ref, "title": wrapper.get("title") or wrapper.get("name"),
                      "authors": names(wrapper.get("authors_objects")) or names(wrapper.get("authors")),
                      "readers": names(wrapper.get("narrators")) or names(wrapper.get("readers")),
                      "cover": cover_of(wrapper), "description": wrapper.get("annotation") or wrapper.get("description"),
                      "age": wrapper.get("age_restriction", wrapper.get("age_rating")), "raw": entry}
            self.resources[key] = record
            if kind == "post_v6" and isinstance(wrapper.get("resource"), dict):
                nested = wrapper["resource"]
                record["resource"] = self.resource(nested, wrapper.get("resource_type"))
            if kind in {"bookshelf","shelf","collection","series","book_series","serial"}:
                # Relate only material actually embedded in this response. An external
                # link or a total count does not establish a collection's membership.
                arrays=[(None,wrapper[k]) for k in ("objects","resources","items") if isinstance(wrapper.get(k),list)]
                if not arrays:
                    arrays=[(ARRAY_TYPES[k],wrapper[k]) for k in ("books","audiobooks","comics","comicbooks") if isinstance(wrapper.get(k),list)]
                if len(arrays)==1:
                    inferred,members=arrays[0]
                    record["members"]=[self.resource(m,inferred) for m in members if isinstance(m,dict)]

        return ref

    def continuation(self, doc, url, mode, continuation_page):
        meta = doc.get("meta") if isinstance(doc.get("meta"), dict) else {}
        links = doc.get("links") if isinstance(doc.get("links"), dict) else {}
        cursor = next((meta[k] for k in CURSORS[mode] if meta.get(k) is not None), None)
        direct = meta.get("next_url") or links.get("next") or doc.get("next_url")
        if isinstance(direct, dict):
            direct = direct.get("href")
        if direct:
            candidate = safe_url(urljoin(url, str(direct)), route=urlsplit(url).path)
            if candidate:
                return candidate, cursor, True
        if cursor is None and not direct:
            if (continuation_page or any(k in meta and meta[k] is None for k in CURSORS[mode])
                    or meta.get("has_more") is False or meta.get("has_next") is False
                    or any(k in obj and obj[k] is None for obj, k in ((meta, "next_url"), (links, "next"), (doc, "next_url")))):
                return None, None, True
        # Only infer a parameter when that exact subsequent GET exists in a saved client session.
        if cursor is not None:
            path = urlsplit(url).path
            current = dict(parse_qsl(urlsplit(url).query))
            candidates = []
            for observed in self.fetch.captured.keys() | self.fetch.cached.keys():
                if observed == url or urlsplit(observed).path != path:
                    continue
                query = dict(parse_qsl(urlsplit(observed).query))
                changes = [k for k, v in query.items() if v != current.get(k)]
                if current.keys() <= query.keys() and len(changes) == 1 and query[changes[0]] == str(cursor):
                    candidates.append(observed)
            if len(candidates) == 1:
                return candidates[0], cursor, True
        self.reasons.add("pagination_contract_unresolved")
        self.cursors.append({"kind": mode, "page": url, "cursor": cursor})
        return None, cursor, False

    def pages(self, url, mode, extract):
        seen_urls, seen_ids, prior_cursor = set(), set(), None
        previous = None
        while url:
            if url in seen_urls:
                self.problem("pagination_stalled", url)
                return
            seen_urls.add(url)
            doc = self.load(url)
            if doc is None:
                return
            rows = extract(doc)
            if rows is None:
                self.problem(mode + "_structure_unrecognized", url)
                return
            if mode == "sections":
                ids = {identifier(r.get("uuid") or r.get("id") or r.get("slug")) for r in rows if isinstance(r, dict)}
            else:
                ids = {(r.get("type"), r.get("uuid")) for r in rows if r.get("uuid")}
            ids.discard(None)
            next_url, cursor, resolved = self.continuation(doc, url, mode, bool(previous))
            if previous and (not ids - seen_ids or (cursor is not None and cursor == prior_cursor)):
                self.problem("pagination_stalled", url)
                return
            if previous:
                keys = dict(parse_qsl(urlsplit(url).query))
                before = dict(parse_qsl(urlsplit(previous).query))
                changed = [key for key, val in keys.items() if val != before.get(key)]
                evidence = {"kind": mode, "path": urlsplit(url).path, "parameters": changed}
                if evidence not in self.verified:
                    self.verified.append(evidence)
            seen_ids.update(ids)
            self.counts[mode + "Pages"] += 1
            yield url, rows, doc.get("meta"), resolved
            previous, prior_cursor, url = url, cursor, next_url

    def section_rows(self, doc):
        body = doc.get("section", doc)
        if not isinstance(body, dict):
            return None
        if isinstance(body.get("objects"), list):
            return [self.resource(o) for o in body["objects"]]
        included = [(name, kind) for name,kind in ARRAY_TYPES.items() if isinstance(body.get(name), list)]
        if not included:
            return None
        return [self.resource(o, kind) for name,kind in included for o in body[name]]

    def collect_section(self, key, section):
        keep = ("uuid", "id", "slug", "title", "section_type", "objects_type", "all_url")
        shelf = {k: section.get(k) for k in keep}
        shelf.update(showcase=key, placements=[], pages=[])
        self.sections.append(shelf)
        objects = section.get("objects")
        if not isinstance(objects, list):
            self.reasons.add("section_preview_structure_unrecognized")
        initial = [self.resource(obj) for obj in objects or []] if isinstance(objects, list) else []
        shelf["placements"].extend(initial)
        root = "/api/v5/showcases/" + "/".join(key) + "/sections/"
        slug = section.get("slug")
        link = safe_url(section.get("all_url"))
        if link:
            path = urlsplit(link).path
            if not path.startswith(root) or (slug and path not in (root + str(slug), root + str(slug) + "/resources")):
                link = None
        if not link and isinstance(slug, str) and re.fullmatch(TOKEN, slug):
            link = ORIGIN + root + slug + "/resources"
        if not link:
            self.reasons.add("section_route_unavailable")
            return
        counts = Counter((ref["type"], ref["uuid"]) for ref in initial)
        preview_types = {ref["type"] for ref in initial}
        observed_types = set()
        saw_items = False
        for loc, rows, meta, _ in self.pages(link, "resources", self.section_rows):
            shelf["pages"].append({"url": loc, "meta": meta, "placements": rows})
            for ref in rows:
                saw_items = True
                rk = (ref["type"], ref["uuid"])
                observed_types.add(rk[0])
                if counts[rk] > 0:
                    counts[rk] -= 1
                else:
                    shelf["placements"].append(ref)
        if saw_items and (len(preview_types) > 1 or section.get("objects_type") == "mixed") and preview_types - observed_types:
            self.reasons.add("mixed_section_typed_subset")
            self.differences.append({"showcase": key, "section": slug, "previewTypes": sorted(str(x) for x in preview_types),
                                     "resourceTypes": sorted(str(x) for x in observed_types)})

    def run(self):
        queue = deque()
        root = ORIGIN + ROOT_ROUTE
        doc = self.load(root)
        if doc is not None:
            self.nav(doc, None, queue, root)
        while queue:
            key = queue.popleft()
            base = "/showcases/" + "/".join(key)
            url = ORIGIN + "/api/v5" + base + "/navigation"
            nav = self.load(url)
            if nav is not None:
                self.nav(nav, key, queue, url)
            show = {"showcase": key, "pages": [], "sections": []}
            self.shows.append(show)
            for loc, rows, meta, _ in self.pages(ORIGIN + "/api/v6" + base + "/content", "sections",
                    lambda data: data.get("showcase", {}).get("sections") if isinstance(data.get("showcase"), dict)
                    and isinstance(data["showcase"].get("sections"), list) else None):
                show["pages"].append({"url": loc, "meta": meta})
                for row in rows:
                    if not isinstance(row, dict):
                        self.problem("section_structure_unrecognized", loc)
                        continue
                    show["sections"].append({k: row.get(k) for k in ("uuid", "id", "slug")})
                    self.collect_section(key, row)
        self.counts.update(discoveredShowcases=len(self.nodes), readShowcases=sum(bool(s["pages"]) for s in self.shows),
                           sections=len(self.sections), placements=sum(len(s["placements"]) for s in self.sections),
                           uniqueResources=len(self.resources), apiAttempts=self.fetch.attempts)
        for key in ("rootPositions", "sectionsPages", "resourcesPages"):
            self.counts.setdefault(key, 0)
        coverage = {"mode":"anonymous", "language":"ru", "started":self.started, "finished":now(),
                    "scope":"showcases reachable from Russian root navigation", "counts":dict(self.counts),
                    "complete":not self.reasons, "reasons":sorted(self.reasons), "errors":self.errors,
                    "unresolvedCursors":self.cursors, "confirmedPagination":self.verified,
                    "unknownTypes":dict(self.unknown), "mixedSectionDifferences":self.differences}
        outputs = {"coverage":coverage, "requests":self.fetch.requests,
                   "navigation":{"nodes":list(self.nodes.values()), "edges":self.edges}, "showcases":self.shows,
                   "sections":self.sections, "resources":list(self.resources.values())}
        for name, data in outputs.items():
            write(self.fetch.out / (name + ".json"), data)
        self.fetch.progress.unlink(missing_ok=True)
        return coverage


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True, type=Path, help="new export or same directory to resume")
    parser.add_argument("--request-limit", type=int, default=5000, help="maximum anonymous GET attempts")
    parser.add_argument("--har", type=Path, help="saved sanitized anonymous session with response bodies")
    parser.add_argument("--offline", action="store_true", help="use only captured responses and cached JSON")
    args = parser.parse_args()
    if args.request_limit < 1:
        parser.error("request limit must be positive")
    try:
        result = Crawl(Fetcher(args.output, args.request_limit, args.offline, args.har)).run()
    except (OSError, ValueError, KeyError, TypeError) as error:
        parser.exit(1, "Could not read the local capture or export folder: " + str(type(error).__name__) + "\n")
    print(json.dumps({k:result[k] for k in ("mode","complete","counts","reasons")}, ensure_ascii=False))
    return 0 if result["complete"] else 2


if __name__ == "__main__":
    sys.exit(main())
