"""Import owner-identified Bookmate recommendations previously exported by an authorized client.

normalize(payload, uid) accepts books/audiobooks shelves, responses named recommendations
and audio-recommendations, or a list of saved MCP request/response pairs under mcp. A
JSON-RPC response without its request can be placed in the corresponding format branch.
The owner identifier is required on the export. It never grants network access.
"""

import json
import re
from urllib.parse import parse_qsl, urlsplit


class BookmateExportError(ValueError):
    pass


class BookmateResponseError(BookmateExportError):
    """A captured response was unsuccessful. Provider response bodies may be private."""


FORMATS = {"book": "book", "books": "book", "книга": "book", "книги": "book",
           "audio": "audiobook", "audiobook": "audiobook", "audiobooks": "audiobook",
           "аудиокнига": "audiobook", "аудиокниги": "audiobook"}
LABEL = {"book": "Книги для вас", "audiobook": "Аудиокниги для вас"}
BRANCH = {"book": "books", "audiobook": "audiobooks"}


def _owner(record, uid, required=False):
    claimed = [record[field] for field in ("ownerUid", "ownerPuid") if field in record]
    for field in ("user", "owner", "account"):
        account = record.get(field)
        if isinstance(account, dict):
            claimed.extend(account[key] for key in ("puid", "yandexUid") if key in account)
            if field == "owner" and "uid" in account:
                claimed.append(account["uid"])
    if (required and not claimed) or any(str(value) != uid for value in claimed):
        raise BookmateExportError("Bookmate export must identify the selected Yandex account")


def _kind(value):
    kind = FORMATS.get(str(value).strip().lower())
    if not kind:
        raise BookmateExportError("Unrecognized Bookmate content type")
    return kind


def _check_response(value):
    status = value.get("status", value.get("httpStatus"))
    if status is not None:
        if not str(status).isdigit() or not 200 <= int(status) < 300:
            code = str(status) if str(status).isdigit() else "unknown"
            raise BookmateResponseError(f"Bookmate export contains an unsuccessful HTTP response ({code})")
    if value.get("error") is not None or value.get("isError") is True:
        raise BookmateResponseError("Bookmate export contains an unsuccessful provider or MCP response")


def _location(value, *, download=False):
    """The private builder materializes download locations before writing the portable manifest."""
    if not isinstance(value, str) or not value.strip():
        return ""
    value = value.strip()
    try:
        url = urlsplit(value)
        if url.scheme:
            if url.scheme != "https" or not url.hostname or url.username or url.password or url.fragment:
                return ""
            if download:
                return value
            return value if all(k.lower() in {"width", "height", "size", "format", "quality", "w", "h"}
                                for k, _ in parse_qsl(url.query, keep_blank_values=True)) else ""
        if (not download or url.netloc or url.query or url.fragment or value.startswith("/")
                or "\\" in value or ".." in value.split("/")):
            return ""
        return value
    except ValueError:
        return ""


def _edition(entry, expected):
    if not isinstance(entry, dict):
        raise BookmateExportError("Bookmate edition must be an object")
    kind = _kind(entry.get("type", entry.get("content_type", entry.get("contentType", expected))))
    if expected is not None and kind != expected:
        raise BookmateExportError("Bookmate edition belongs to a different media format")
    title = entry.get("title")
    identity = entry.get("uuid") or entry.get("id")
    url = _location(entry.get("url") or entry.get("public_url"))
    host = urlsplit(url).hostname
    public = re.fullmatch(r"/(books|audiobooks)/([A-Za-z0-9_-]{1,128})/?", urlsplit(url).path)
    if public and host in {"books.yandex.ru", "bookmate.com", "www.bookmate.com", "bookmate.ru"}:
        if _kind(public[1]) != kind:
            raise BookmateExportError("Bookmate edition link conflicts with its media format")
        if entry.get("uuid") and str(entry["uuid"]) != public[2]:
            raise BookmateExportError("Bookmate edition UUID conflicts with its public URL")
        identity = public[2]
    if not isinstance(title, str) or not title.strip() or type(identity) not in (str, int):
        raise BookmateExportError("Bookmate edition needs a title and a stable ID or a public edition URL")
    slug = str(identity).removeprefix("yb-")
    if not re.fullmatch(r"[A-Za-z0-9_-]{1,128}", slug):
        raise BookmateExportError("Unsupported Bookmate edition ID")
    subtitle = entry.get("subtitle") or entry.get("author") or entry.get("authors") or ""
    if isinstance(subtitle, list):
        names = [a.get("name") if isinstance(a, dict) else a for a in subtitle]
        subtitle = ", ".join(name.strip() for name in names if isinstance(name, str) and name.strip())
    cover = entry.get("image") or entry.get("cover") or entry.get("cover_url")
    cover_location = cover
    if isinstance(cover, dict):
        cover_location = cover.get("original") or cover.get("large") or cover.get("url") or cover.get("medium")
    description = entry.get("description") or entry.get("annotation")
    if not url and entry.get("uuid"):
        url = "https://books.yandex.ru/" + BRANCH[kind] + "/" + slug + "/"
    media = entry.get("preview_url") or entry.get("media")
    image_location = _location(cover_location, download=True)
    media_location = _location(media, download=True)
    if (cover and not image_location) or (media and not media_location):
        raise BookmateExportError("Bookmate media or cover needs a download URL or a relative file path")
    details = {}
    if entry.get("uuid") or (public and host in {"books.yandex.ru","bookmate.com","www.bookmate.com","bookmate.ru"}):
        details["uuid"] = slug
    def names(raw):
        if isinstance(raw,str):
            return [raw.strip()] if raw.strip() else []
        return [name.strip() for member in raw if isinstance(name := member.get("name") if isinstance(member,dict)
                else member,str) and name.strip()] if isinstance(raw,list) else []
    for key, raw in (("authors", entry.get("authors_objects") or entry.get("authors") or entry.get("author")),
                     ("readers", entry.get("narrators") or entry.get("readers"))):
        people=names(raw)
        if people: details[key]=people
    if details.get("authors"): subtitle=", ".join(details["authors"])
    for key, options in {"publisher":("publisher_name","publisher"),"isbn":("isbn",),"pages":("pages","page_count"),
                         "age":("age_restriction","age_rating"),"duration":("duration",),"language":("language",),
                         "publicationDate":("publication_date","published_at")}.items():
        val=next((entry[k] for k in options if k in entry),None)
        if isinstance(val,str) and val.strip() or isinstance(val,int) and not isinstance(val,bool):
            details[key]=str(val).strip()
    return {"id": "yb-" + slug, "type": kind, "title": title.strip(),
            "subtitle": subtitle.strip() if isinstance(subtitle, str) else "",
            "description": description.strip() if isinstance(description, str) else "",
            "image": image_location, "media": media_location,
            "url": url, **({"bookDetails":details} if details else {})}


def _ranked(items):
    """Unranked lists preserve the provider order. Equal ranks keep their relative order."""
    def rank(row):
        if isinstance(row, dict) and re.fullmatch(r"[0-9]+", str(row.get("rank", ""))):
            return int(row["rank"])
        return float("inf")
    return sorted(items, key=rank)


def _shelves(value, kind, uid):
    if isinstance(value, dict):
        _check_response(value)
        _owner(value, uid)
        if "body" in value:
            return _shelves(value["body"], kind, uid)
        if value.get("jsonrpc") == "2.0":
            return _shelves(value.get("result"), kind, uid)
        if "structuredContent" in value:
            return _shelves(value["structuredContent"], kind, uid)
        if "content" in value:
            parts = value["content"]
            if not isinstance(parts, list):
                raise BookmateExportError("Malformed Bookmate MCP content")
            rows = []
            for part in parts:
                if isinstance(part, dict) and part.get("type") == "text":
                    rows.extend(_shelves(part.get("text"), kind, uid))
            if not any(isinstance(p, dict) and p.get("type") == "text" for p in parts):
                raise BookmateExportError("Bookmate MCP response contains no serialized text result")
            return rows
        if "shelves" in value:
            value = value["shelves"]
        elif "items" in value:
            value = [value]
        elif kind is not None and BRANCH[kind] in value:
            value = value[BRANCH[kind]]
        elif kind is None and any(key in value for key in BRANCH.values()):
            return [shelf for media, key in BRANCH.items() if key in value
                    for shelf in _shelves(value[key], media, uid)]
        elif "recommendations" in value:
            value = value["recommendations"]
    if isinstance(value, str):
        try:
            decoded = json.loads(value)
        except ValueError:
            raise BookmateExportError("Bookmate response does not contain JSON") from None
        if not isinstance(decoded, (dict, list)):
            raise BookmateExportError("Malformed serialized Bookmate result")
        return _shelves(decoded, kind, uid)
    if not isinstance(value, list):
        raise BookmateExportError("Unsupported Bookmate response shape")
    if value and all(isinstance(row, dict) and "items" not in row for row in value):
        value = [{"items": value}]
    result = []
    for shelf in _ranked(value):
        if not isinstance(shelf, dict) or not isinstance(shelf.get("items"), list):
            raise BookmateExportError("Bookmate shelf must contain an ordered list of editions")
        _owner(shelf, uid)
        title = shelf.get("title")
        if title is not None and (not isinstance(title, str) or not title.strip()):
            raise BookmateExportError("Bookmate shelf title is invalid")
        identity = shelf.get("uuid", shelf.get("id"))
        shelf_info = {}
        if identity is not None:
            if type(identity) not in (str, int) or not str(identity).strip():
                raise BookmateExportError("Bookmate shelf ID is invalid")
            shelf_info["id"] = str(identity)
        items = []
        for item in _ranked(shelf["items"]):
            if isinstance(item, dict):
                _owner(item, uid)
            items.append(_edition(item, kind))
        for media in dict.fromkeys(row["type"] for row in items):
            result.append((media, {**shelf_info, "title": title.strip() if title else LABEL[media],
                                   "items": [row for row in items if row["type"] == media]}))
        if not items and title and kind:
            result.append((kind, {**shelf_info, "title": title.strip(), "items": []}))
    return result


def normalize(payload, uid):
    uid = str(uid)
    if not re.fullmatch(r"[1-9][0-9]{0,19}", uid) or not isinstance(payload, dict):
        raise BookmateExportError("Bookmate requires an account UID and a JSON object")
    _check_response(payload)
    _owner(payload, uid, required=True)
    responses = payload.get("responses", payload)
    if not isinstance(responses, dict):
        raise BookmateExportError("Bookmate responses must be keyed by media format")
    _owner(responses, uid)
    result = {"books": [], "audiobooks": []}
    found = False
    for key, route in (("book", "recommendations"), ("audiobook", "audio-recommendations")):
        branch = BRANCH[key]
        for name in (branch, route):
            if name in responses:
                result[branch].extend(shelf for _, shelf in _shelves(responses[name], key, uid))
                found = True
    if "mcp" in payload:
        pairs = payload["mcp"]
        if not isinstance(pairs, list):
            raise BookmateExportError("Bookmate MCP capture must contain request/response pairs")
        for pair in pairs:
            if not isinstance(pair, dict):
                raise BookmateExportError("Malformed Bookmate MCP capture")
            _owner(pair, uid)
            request, response = pair.get("request"), pair.get("response")
            if not isinstance(request, dict) or not isinstance(response, dict):
                raise BookmateExportError("Bookmate MCP request or response is missing")
            params = request.get("params", {})
            if (request.get("method") != "tools/call" or not isinstance(params, dict)
                    or params.get("name") != "recommend_books"):
                raise BookmateExportError("Capture must contain the personal recommend_books tool")
            if request.get("id") is None or request["id"] != response.get("id"):
                raise BookmateExportError("Mismatched Bookmate JSON-RPC request and response IDs")
            args = params.get("arguments", {})
            if not isinstance(args, dict):
                raise BookmateExportError("Malformed Bookmate recommendation arguments")
            kind = _kind(args["content_type"]) if args.get("content_type") else None
            for media, shelf in _shelves(response, kind, uid):
                result[BRANCH[media]].append(shelf)
            found = True
    if not found:
        raise BookmateExportError("Bookmate export contains no recommendation responses")
    return result
