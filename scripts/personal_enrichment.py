"""Optional public entity metadata for the owner's raw import, before media localization."""
import json
import os
import re
import time
from collections import Counter
from urllib.error import HTTPError, URLError
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener

from kinopoisk_ott import canonical_film_url
from personal_kinopoisk import film_facts, film_seconds

DEEZER = "https://api.deezer.com"
KINO = "https://api.poiskkino.dev"
KINO_UNOFFICIAL = "https://kinopoiskapiunofficial.tech"
ART = {"image", "artistImage", "cinemaLogo", "cinemaBackdrop"}


def text(value):
    return value.strip() if isinstance(value, str) else ""


def web_url(value):
    try:
        url = urlsplit(text(value))
        if url.scheme == "https" and url.hostname and not url.username and not url.password and url.port in (None, 443):
            return url
    except ValueError:
        pass
    return None


def public_id(item):
    kind, key = item["type"], str(item["id"])
    if kind == "ott-title":
        link = canonical_film_url(item.get("kinopoiskUrl")) or canonical_film_url(item.get("url"))
        return link.split("/")[-2] if link else None
    movie = kind in {"movie", "series"}
    if not movie and kind not in {"artist","album","track"}:
        return None
    prefix = "kp-" if movie else "dz-"
    match = re.fullmatch(prefix + r"([1-9][0-9]{0,17})", key)
    typed = match[1] if match else ""
    parsed = web_url(item.get("url"))
    if parsed:
        hosts = {"www.kinopoisk.ru","kinopoisk.ru"} if movie else {"www.deezer.com","deezer.com"}
        if parsed.hostname in hosts:
            path = r"/(film|series)/([1-9][0-9]{0,17})/?" if movie else r"/(?:[a-z]{2}/)?(artist|album|track)/([1-9][0-9]{0,17})/?"
            matched = re.fullmatch(path, parsed.path)
            if not matched or (matched[1] == "film" and kind != "movie") or (matched[1] != "film" and matched[1] != kind):
                return None
            if typed and typed != matched[2]:
                return None
            return matched[2]
    return typed or None


def provider_image(row, name, alternate):
    value = row.get(name)
    return text(value.get("url")) if isinstance(value, dict) else text(row.get(alternate))


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def request_json(url, headers):
    with build_opener(NoRedirect).open(Request(url,headers=headers), timeout=5) as response:
        data = response.read(2 * 1024 * 1024 + 1)
    if len(data)>2*1024*1024:
        raise ValueError("Public catalog response exceeds limit")
    payload = json.loads(data)
    if not isinstance(payload,dict):
        raise ValueError("Invalid public catalog object")
    return payload


def items(source):
    rows = list(source.get("items", [])) + list(source.get("stations", []))
    for service in ("music","cinema"):
        for shelf in source.get(service, []):
            rows.extend(shelf["items"])
    for children in source.get("children",{}).values():
        rows.extend(children)
    return list({id(row):row for row in rows}.values())


class Enricher:
    def __init__(self, budget=32, fetch=None, keys=None, delay=.2):
        if type(budget)!=int or budget<0:
            raise ValueError("Expected a nonnegative metadata request budget")
        self.budget = budget
        self.fetch = fetch or request_json
        self.delay = delay
        self.keys = keys if keys is not None else {
            KINO: os.environ.get("YAPS_POISKKINO_API_KEY", ""),
            KINO_UNOFFICIAL: os.environ.get("YAPS_KINOPOISK_UNOFFICIAL_API_KEY",""),
        }
        self.answers = {}
        self.blocked = set()
        self.last = {}
        self.stats = Counter()
        self.optional = {}

    def lookup(self, provider, path):
        key = provider + path
        if key in self.answers:
            return self.answers[key]
        if provider in self.blocked:
            return {}
        if self.stats["requests"] >= self.budget:
            self.stats["budgetReached"] = 1
            return {}
        if provider != DEEZER and not self.keys.get(provider):
            return {}
        pause = self.last.get(provider,0) + self.delay - time.monotonic()
        if pause>0:
            time.sleep(pause)
        self.last[provider] = time.monotonic()
        headers = {"Accept":"application/json"}
        if provider != DEEZER:
            headers["X-API-KEY"] = self.keys[provider]
        self.stats["requests"] += 1
        try:
            row = self.fetch(key,headers)
            if not isinstance(row,dict) or "error" in row:
                if isinstance(row,dict) and isinstance(row.get("error"),dict) and row["error"].get("code")==4:
                    self.blocked.add(provider)
                row = {}
        except HTTPError as error:
            if error.code in (401,402,403,429) or error.code >= 500:
                self.blocked.add(provider)
            row = {}
        except (URLError,OSError,ValueError):
            self.blocked.add(provider)
            row = {}
        if not row:
            self.stats["unavailable"] += 1
        self.answers[key] = row
        return row

    def fill(self,item,fields):
        for field,value in fields.items():
            if not value or item.get(field):
                continue
            if field in ART:
                if not web_url(value):
                    continue
                self.optional.setdefault(id(item),set()).add(field)
            item[field] = value
            self.stats["fieldsAdded"] += 1

    def apply(self,service,source):
        if service not in ("music","kinopoisk"):
            return
        entries = items(source)
        if service == "kinopoisk":
            for entry in entries:
                identity = public_id(entry)
                if identity:
                    self.movie(entry,identity)
                else:
                    self.stats["unmapped"] += 1
            return
        MusicCatalog(self,source,entries).run()

    def movie(self, item, identity):
        kind = item["type"]
        if kind == "ott-title":
            link = canonical_film_url(item.get("kinopoiskUrl")) or canonical_film_url(item.get("url"))
            kind = "series" if "/series/" in link else "movie"
        expected_series = kind == "series"
        for provider,prefix,id_field in [(KINO,"/v1.4/movie/","id"),(KINO_UNOFFICIAL,"/api/v2.2/films/","kinopoiskId")]:
            row = self.lookup(provider,prefix+identity)
            if str(row.get(id_field)) != identity:
                continue
            kind = text(row.get("type")).lower()
            series = row.get("isSeries") if isinstance(row.get("isSeries"),bool) else None
            if kind in {"tv-series", "series", "mini-series", "animated-series", "tv_series", "mini_series", "tv_show", "tv-show"}:
                series = True
            elif kind in {"movie", "film", "cartoon", "anime", "video"}:
                series = False
            if series is not None and series != expected_series:
                continue
            year = row.get("year")
            self.fill(item,{
                "description":text(row.get("description")) or text(row.get("shortDescription")),
                "altTitle":text(row.get("alternativeName")) or text(row.get("nameOriginal")) or text(row.get("nameEn")),
                "subtitle":str(year) if type(year)==int and 1800<=year<=2200 else "",
                "duration":film_seconds(row,expected_series),
                "image":provider_image(row, "poster", "posterUrl"), "cinemaLogo":provider_image(row, "logo", "logoUrl"), "cinemaBackdrop":provider_image(row, "backdrop", "coverUrl"),
                "url":"https://www.kinopoisk.ru/"+("series" if expected_series else "film")+"/"+identity+"/",
            })
            facts = item.get("filmDetails", {}).copy()
            self.fill(facts, film_facts(row))
            if facts:
                item["filmDetails"] = facts
            break


class MusicCatalog:
    def __init__(self,enricher,source,entries):
        self.e = enricher
        self.source = source
        self.original = entries
        self.by_provider = {}
        self.by_key = {}
        for item in entries:
            if item["type"] in ("track","album","artist"):
                self.by_key[item["type"],item["id"]] = item
                remote = public_id(item)
                if remote:
                    self.by_provider.setdefault((item["type"],remote),item)

    def entity(self, kind, row):
        if not isinstance(row,dict):
            return None
        identity = str(row.get("id",""))
        if not re.fullmatch(r"[1-9][0-9]{0,17}",identity) or row.get("type",kind) != kind:
            return None
        key = (kind,identity)
        title = text(row.get("name" if kind=="artist" else "title"))
        entry = self.by_provider.get(key)
        if not entry and title:
            local_key = (kind,"dz-"+identity)
            if local_key in self.by_key:
                return None
            entry = {"id":local_key[1],"type":kind,"title":title}
            self.by_provider[key] = self.by_key[local_key] = entry
            self.source.setdefault("items",[]).append(entry)
            self.e.stats["entitiesAdded"]+=1
        if entry:
            self.attributes(entry,row,identity)
        return entry

    def relation(self, entry, row, kind, field):
        related = row.get(kind)
        if not isinstance(related, dict):
            return {}
        explicit = entry.get(field)
        if explicit:
            source = self.by_key.get((kind, explicit), {"type":kind,"id":explicit})
            if public_id(source) != str(related.get("id", "")):
                return {}
        return related

    def attributes(self, entry, row, identity):
        kind = entry["type"]
        prefix = "picture" if kind=="artist" else "cover"
        artist = self.relation(entry, row, "artist", "artistId")
        album = self.relation(entry, row, "album", "relatedId")
        art = album if kind=="track" else row
        duration = row.get("duration")
        self.e.fill(entry,{"image":text(art.get(prefix+"_big")) or text(art.get(prefix+"_medium")),
                "artistImage":text(artist.get("picture_big")) or text(artist.get("picture_medium")),
                "subtitle":text(artist.get("name")) if kind!="artist" else "",
                "albumTitle":text(album.get("title")), "duration":duration if type(duration)==int and duration>0 else 0,
                "url":"https://www.deezer.com/"+kind+"/"+identity})

    def record(self,item,row,remote):
        self.attributes(item,row,remote)
        artist = self.entity("artist", self.relation(item, row, "artist", "artistId"))
        album = self.entity("album", self.relation(item, row, "album", "relatedId"))
        self.e.fill(item,{"artistId":artist["id"] if artist else "", "relatedId":album["id"] if album else ""})

    def run(self):
        pending = list(self.original)
        original_count = len(pending)
        scheduled = {(entry["type"],entry["id"]) for entry in pending}
        for number,entry in enumerate(pending):
            remote = public_id(entry)
            kind = entry["type"]
            if kind not in ("artist","album","track"):
                continue
            if not remote:
                self.e.stats["unmapped"] += 1
                continue
            row = self.e.lookup(DEEZER,f"/{kind}/{remote}")
            if str(row.get("id")) != remote or row.get("type",kind) != kind:
                continue
            self.record(entry,row,remote)
            if number < original_count and kind == "track":
                # Only traverse the actual parents of exported tracks. Popular-track results
                # do not recursively grow the listener's catalog or spend the owner's quota.
                for parent_kind,field in (("album","relatedId"),("artist","artistId")):
                    parent_key = (parent_kind,entry.get(field))
                    if parent_key in self.by_key and parent_key not in scheduled:
                        pending.append(self.by_key[parent_key])
                        scheduled.add(parent_key)
            key = kind+":"+entry["id"]
            children = self.source.setdefault("children",{})
            if kind=="track" or key in children:
                continue
            if kind=="album":
                listing = row.get("tracks")
                # An album page can contain a truncated tracklist. Only insert a complete catalog listing.
                if not isinstance(listing,dict) or listing.get("next"):
                    listing = self.e.lookup(DEEZER,f"/album/{remote}/tracks?limit=100")
            else:
                listing = self.e.lookup(DEEZER,f"/artist/{remote}/top?limit=10")
            if not isinstance(listing,dict) or not isinstance(listing.get("data"),list) or (kind=="album" and listing.get("next")):
                continue
            if kind == "album":
                expected = listing.get("total", row.get("nb_tracks"))
                if type(expected) is int and len(listing["data"]) != expected:
                    continue
            records = []
            seen = set()
            for member in listing["data"]:
                if not isinstance(member,dict):
                    continue
                credit = member.get("artist") if isinstance(member.get("artist"),dict) else {}
                release = member.get("album") if isinstance(member.get("album"),dict) else {}
                if kind=="album" and release.get("id") is not None and str(release["id"])!=remote:
                    continue
                if kind=="artist" and str(credit.get("id",""))!=remote:
                    continue
                existing = self.by_provider.get(("track", str(member.get("id", ""))))
                if existing and kind == "album" and existing.get("relatedId") not in (None, "", entry["id"]):
                    continue
                track = self.entity("track",member)
                if track and track["id"] not in seen:
                    seen.add(track["id"])
                    self.record(track,member,str(member["id"]))
                    if kind=="album":
                        self.e.fill(track,{"relatedId":entry["id"],"albumTitle":entry["title"],"image":entry.get("image")})
                    records.append(track)
            if records and (kind != "album" or len(records) == len(listing["data"])):
                children[key] = records
                self.e.stats["collectionsAdded"]+=1
