"""Compose the personal home from the owner's source shelves, events and optional explicit bindings."""
from collections import Counter
from datetime import date, datetime, timezone
import hashlib
import math
import re
import unicodedata

ROLES = {
    "favorites": "Моё избранное",
    "musicForYou": "Музыка для вас",
    "booksForYou": "Книги для вас",
    "cinemaTop": "Топ-10 за месяц Кинопоиска",
    "popularMusic": "Популярная музыка",
    "booksTop": "Топ-10 за месяц книг",
}
DOMAINS = {"favorites": {"music", "cinema", "books", "audiobooks"}, "musicForYou": {"music"},
           "booksForYou": {"books", "audiobooks"}, "cinemaTop": {"cinema"}, "popularMusic": {"music"},
           "booksTop": {"books", "audiobooks", "publicBooks"}}
SERVICE = {"kinopoisk":"cinema","bookmate":"books","music":"music"}
TYPES = {"cinema":{"movie","series","episode","video","ott-title","ott-channel","ott-collection","ott-showcase"},
         "books":{"book","audiobook"},"music":{"track","album","playlist","artist","station"}}
HISTORY_TYPES = {"movie","series","episode","video","ott-title","book","audiobook","track","album","playlist","station"}
CONSUMPTION_TIMES = ("consumedAt","playedAt","lastPlayedAt","watchedAt","lastWatchedAt","readAt","lastReadAt",
                     "consumed_at","played_at","watched_at","read_at","last_played_at","last_read_at","last_watched_at")
TIMES = ("at","lastUsedAt","last_used_at",*CONSUMPTION_TIMES)
EVENT_FIELDS = {
    "recently": {"recently":None,"history":None,"recentlyPlayed":None,"listeningHistory":None,
                 "recentTrackIds":"track","recentlyPlayedTracks":"track","watchHistory":None,"continueWatching":None,
                 "readingHistory":None,"continueReading":"book","readingNow":"book","recentBooks":"book",
                 "recentlyReadBooks":"book","recentAudiobooks":"audiobook","continueListening":"audiobook"},
    "favoriteItems": {"favorites":None,"favourites":None,"likedTracks":"track","favoriteTracks":"track",
                      "likedTrackIds":"track","favoriteTrackIds":"track","likedArtists":"artist",
                      "favoriteArtists":"artist","likedArtistIds":"artist","favoriteArtistIds":"artist",
                      "favoriteFilms":None,"favoriteBooks":"book","favoritePlaylists":"playlist"}}
FAV = {"favorite","favorites","favourites","liked","liked tracks","liked artists","liked films","favorite tracks",
       "мое избранное","избранное","мне нравится","любимое","любимые треки","любимые книги","любимые фильмы"}
HISTORY = {"continue watching","continue reading","continue listening","watch history","reading history","listening history",
           "recently played","recently read","recently listened","просмотрено недавно","история просмотров",
           "продолжить просмотр","продолжайте смотреть","продолжить чтение","сейчас читаю","читаю",
           "продолжить слушать","слушали недавно","недавно слушали","недавно читали"}
FOR_YOU = {"for you","recommendations","personal recommendations","для вас","рекомендации для вас",
           "personalized recommendations","персональные рекомендации","рекомендуем вам"}
POPULAR = {"popular music","popular tracks","top tracks chart","music chart","чарт треков","чарт музыки",
           "популярная музыка","популярные треки","чарт яндекс музыки","топ чарта"}
STAMP_FIELDS = {"at","positionMs","durationMs","progress"}


def require(condition, reason):
    if not condition:
        raise ValueError("Personal storefront: " + reason)


def words(value):
    return " ".join(re.findall(r"[a-zа-я0-9]+", unicodedata.normalize("NFKC", str(value or "")).lower().replace("ё","е")))


def unique(values):
    return list(dict.fromkeys(values))


def digest(value):
    return hashlib.sha256(value.encode()).hexdigest()[:24]


def ref(item):
    return {"type":item["type"], "id":item["id"]}


def identity(item):
    return item["type"], item["id"]


def domain(kind):
    return next((name for name, types in TYPES.items() if kind in types), None)


def month_chart(label):
    tokens = set(words(label).split())
    return bool(tokens & {"month","monthly","месяц","месяца","месячный"}) and bool(tokens & {"топ","топ10","top","top10","чарт","chart"})


def implied(service, signals):
    signals = set(map(words, signals))
    roles = set()
    if service != "publicBooks" and FAV & signals:
        roles.add("favorites")
    if service == "music":
        if signals & (FOR_YOU | {"music for you","музыка для вас","recommended music","recommended albums","personal music"}):
            roles.add("musicForYou")
        if signals & POPULAR:
            roles.add("popularMusic")
    if service in {"books","audiobooks"} and signals & (FOR_YOU | {"книги для вас","аудиокниги для вас","books for you",
            "book recommendations","audio recommendations","audiobooks for you","personal books"}):
        roles.add("booksForYou")
    if any(month_chart(label) for label in signals):
        if service == "cinema":
            roles.add("cinemaTop")
        if service in ("books","audiobooks","publicBooks"):
            roles.add("booksTop")
    return roles, bool(HISTORY & signals and service != "publicBooks")


def sheet_table(catalog):
    rows = []
    for svc in ("cinema","books","audiobooks","music"):
        rows.extend((svc, row, row.get("id"), [ref(item) for item in row["items"]])
                    for row in catalog.get("shelves", {}).get(svc, []))
    public = catalog.get("publicBookShowcase", {})
    for row in public.get("shelves", []):
        refs = []
        for key in row["items"]:
            kind, sep, uid = key.partition(":")
            require(sep and uid, "invalid public edition reference")
            refs.append({"type":kind, "id":uid})
        rows.append(("publicBooks",row, "/".join([*row["showcase"],row["section"]]), refs))
    counters = Counter()
    result = {}
    for svc, row, sid, refs in rows:
        raw_id = str(sid) if sid else None
        stable = ("title-" + digest(row["title"]) if not raw_id else raw_id if
                  re.fullmatch(r"[\w./-]{1,250}",raw_id) and ".." not in raw_id and not raw_id.startswith("/")
                  else "id-" + digest(raw_id))
        base = svc + "/" + stable
        counters[base] += 1
        key = base if counters[base] == 1 else base + "~" + str(counters[base])
        signals = [row["title"], row.get("id"), row.get("section")]
        roles, recent = implied(svc, signals)
        result[key] = {"service":svc,"title":row["title"],"row":row,"items":refs,
                       "roles":roles,"history":recent}
    return result


def inventory(catalog):
    return [{"key":key,"service":r["service"],"title":r["title"],"count":len(r["items"])}
            for key,r in sheet_table(catalog).items()]


def index(catalog, public=False):
    out = {}
    for rows in catalog.get("shelves", {}).values():
        for shelf in rows:
            for item in shelf["items"]:
                out.setdefault(identity(item),item)
    for group in [catalog.get("items", []),catalog.get("stations", []), *catalog.get("children", {}).values()]:
        for item in group:
            out.setdefault(identity(item),item)
    if public:
        for item in catalog.get("publicBookShowcase", {}).get("items", []):
            require(identity(item) not in out,"public and personal item IDs collide")
            out[identity(item)] = item
    return out


def as_catalog(normalized):
    return {**normalized, "shelves": {svc:normalized.get(svc,[]) for svc in ("cinema","books","audiobooks","music")}}


def event_stamp(value):
    require(isinstance(value,str) and len(value) <= 48, "invalid event date")
    if re.fullmatch(r"\d{4}-\d\d-\d\d", value):
        return date.fromisoformat(value).isoformat()
    require("T" in value, "provide an ISO 8601 date or time")
    dt = datetime.fromisoformat(value.replace("Z","+00:00"))
    require(dt.tzinfo is not None, "event time needs a UTC offset")
    return dt.astimezone(timezone.utc).isoformat().replace("+00:00","Z")


def event_fields(data, *, canonical=False):
    result = {}
    names = ("at",) if canonical else TIMES
    at = next((data[k] for k in names if data.get(k) is not None), None)
    if at is not None:
        result["at"] = event_stamp(at)
    for out, aliases, seconds in [
        ("positionMs",("positionMs","playedPositionMs","position_ms","playback_position_ms"),("positionSeconds","playedSeconds","position_sec")),
        ("durationMs",("durationMs","duration_ms"),("durationSeconds","duration_sec"))]:
        for key in ((out,) if canonical else aliases + seconds):
            if data.get(key) is None:
                continue
            n = data[key]
            require(type(n) in (int,float) and math.isfinite(n) and n >= 0, "invalid playback time")
            n = n * 1000 if key in seconds else n
            require(n == int(n) and n < 2**63,"invalid millisecond position or duration")
            result[out] = int(n)
            break
    if "positionMs" in result and "durationMs" in result:
        require(result["positionMs"] <= result["durationMs"],"position exceeds known duration")
    for key in (("progress",) if canonical else ("progress","progressFraction","progressPercent","progress_percent")):
        if data.get(key) is None:
            continue
        n = data[key]
        require(type(n) in (int,float) and math.isfinite(n), "invalid reading fraction")
        n = n / 100 if key in ("progressPercent","progress_percent") else n
        require(0 <= n <= 1,"reading progress must be a fraction")
        result["progress"] = n
        break
    return result


def refs_sorted(events):
    def by_time(event):
        at = event.get("at")
        if not at:
            return (1, 0)
        dt = datetime.fromisoformat((at + "T00:00:00Z" if len(at)==10 else at).replace("Z","+00:00"))
        return (0, -dt.timestamp())
    selected = {}
    for entry in sorted(events, key=by_time):
        # An older observation can never overwrite the progress of the most recent one.
        selected.setdefault(identity(entry),entry)
    return list(selected.values())


def unpack(raw, default):
    if not isinstance(raw, dict):
        return raw, default
    tile = raw.get("item", raw.get("resource", raw))
    if not isinstance(tile, dict):
        return tile, default
    return tile, tile.get("type",tile.get("content_type",default))


def alias(kind, ident):
    if not isinstance(ident, (str,int)) or isinstance(ident,bool):
        return None
    ident = str(ident)
    if ":" in ident:
        tagged, plain = ident.split(":", 1)
        if domain(tagged):
            if kind and tagged != kind:
                return None
            kind,ident = tagged,plain
    kind = {"film":"movie","tv_series":"series","books":"book","audiobooks":"audiobook","audio":"audiobook"}.get(str(kind).lower(),str(kind).lower()) if kind else None
    return kind, ident


def resolve(raw, kind, items, service):
    tile, kind = unpack(raw,kind)
    ident = tile
    if isinstance(tile,dict):
        ident = next((tile[k] for k in ("id","uuid","kinopoiskId","filmId","film_id") if tile.get(k) is not None),None)
    result = alias(kind,ident)
    if not result:
        return None
    kind, ident = result
    variants = {ident}
    if service == "cinema":
        variants.add("kp-" + ident)
    if service == "books":
        variants.add("yb-" + ident)
    kinds = {kind} & TYPES[service] if kind else TYPES[service]
    matches = [items[(k,i)] for k in kinds for i in variants if (k,i) in items]
    return matches[0] if len(matches)==1 else None


def add_tile(name, row, kind, source_dir):
    if not isinstance(row, dict) or not any(row.get(k) for k in ("title","nameRu","nameOriginal","nameEn")):
        return None
    if name == "kinopoisk":
        from personal_kinopoisk import item
        return item(row, "source item", source_dir, True, True)
    if name == "bookmate":
        from personal_bookmate import _edition
        return _edition(row, kind)
    if kind not in TYPES["music"]:
        return None
    from personal_music import tile
    return tile(row, kind, "source item", True)


def collect_evidence(name, payload, normalized, uid, source_dir=None):
    """Call AFTER the provider validates the account, BEFORE asset materialization. Adds real auxiliary entities."""
    from personal_kinopoisk import verify_declared_owners
    def same_owner(obj):
        verify_declared_owners(obj,str(uid),"source evidence")
        for k in ("ownerPuid","puid","yandexUid"):
            if k in obj:
                require(str(obj[k])==str(uid),"evidence contains a different owner")
        for k in ("owner","account","user"):
            if isinstance(obj.get(k),dict):
                for field in ("puid","yandexUid","ownerUid",*(["uid"] if k=="owner" else [])):
                    if field in obj[k]:
                        require(str(obj[k][field])==str(uid),"evidence contains a different account")
    svc = SERVICE[name]
    catalog = as_catalog(normalized)
    table = sheet_table(catalog)
    items = index(catalog)
    output = {"roles":{}, "recently":[], "favoriteItems":[], "unresolved":0}
    if not isinstance(payload,dict):
        return output
    same_owner(payload)
    def register(raw, kind, bucket):
        if isinstance(raw,dict):
            same_owner(raw)
        tile, kind = unpack(raw,kind)
        if isinstance(tile,dict):
            same_owner(tile)
        found = resolve(raw,kind,items,svc)
        if not found and isinstance(tile,dict):
            found = add_tile(name,tile,kind,source_dir)
            if found:
                items[identity(found)] = found
                normalized.setdefault("items",[]).append(found)
        if not found:
            output["unresolved"] += 1
            return
        if bucket in ("recently","favoriteItems"):
            event = ref(found)
            if bucket == "recently":
                if found["type"] not in HISTORY_TYPES:
                    return
                if isinstance(tile,dict):
                    event.update(event_fields(tile))
                if isinstance(raw,dict) and raw is not tile:
                    event.update(event_fields(raw))
            output[bucket].append(event)
        return ref(found)
    if name=="music" and source_dir is not None and ("mainWave" in payload or "users" in payload):
        from personal_music_kit import Kit
        kit = Kit(payload,uid,source_dir,True,True)
        verified = kit.companion(kit.sources.get("sourceEvidence"),"sources/source-evidence.json",required=True)
        require(verified.get("status") in ("verified","partial_verified"),"music evidence is unverified")
        for source in verified.get("sources",[]):
            if not isinstance(source,dict) or source.get("access")!="ok":
                continue
            same_owner(source)
            kind = {"liked_artist":"artist","liked_track":"track","liked_album":"album","liked_playlist":"playlist"}.get(source.get("type"))
            if kind:
                for raw in source.get("items",[]) if isinstance(source.get("items"),list) else []:
                    if isinstance(raw,dict) and not raw.get("title") and isinstance(raw.get("name"),str):
                        raw = {**raw,"title":raw["name"]}
                    register(raw,kind,"favoriteItems")
        payload = kit.pack
    for bucket, groups in EVENT_FIELDS.items():
        for field, kind in groups.items():
            for raw in payload.get(field,[]) if isinstance(payload.get(field),list) else []:
                if bucket=="recently":
                    action = words(raw.get("action") or raw.get("eventType") or raw.get("event")) if isinstance(raw,dict) else ""
                    if action and action not in {"watch","watched","play","played","listen","listened","read","reading",
                                                "continue","consumed","playback","progress","resume","finished","completed"}:
                        continue
                    if field=="history" and not action and not (isinstance(raw,dict)
                            and (set(raw) & (set(CONSUMPTION_TIMES)|{"progress","positionMs","positionSeconds","progressPercent"}))):
                        continue
                register(raw,kind,bucket)
    from personal_mix import collect_mix_evidence
    output["mix"] = collect_mix_evidence(payload,svc,lambda raw,kind:register(raw,kind,None),check_owner=same_owner)
    # Evidence on actual catalog records is independent of shelf ranking or membership.
    plurals = {"tracks":"track","artists":"artist","albums":"album","playlists":"playlist","films":None}
    for group,kind in plurals.items():
        rows = payload.get(group)
        if not isinstance(rows,list):
            continue
        for tile in rows:
            if isinstance(tile,dict):
                if any(tile.get(k) is True for k in ("favorite","favourite","liked","isFavorite")):
                    register(tile,kind,"favoriteItems")
                if any(tile.get(k) is not None for k in CONSUMPTION_TIMES):
                    register(tile,kind,"recently")
    for field in ("shelves","cinema","books","audiobooks","music"):
        rows = payload.get(field)
        if not isinstance(rows,list):
            continue
        for row in rows:
            if not isinstance(row,dict) or not isinstance(row.get("items"),list):
                continue
            same_owner(row)
            rid = row.get("id",row.get("uuid"))
            matches = [(k,r) for k,r in table.items() if (field not in ("books","audiobooks") or r["service"]==field)
                       and (str(rid)==str(r["row"].get("id")) if rid is not None else row.get("title")==r["title"])]
            tags = row.get("tags", [])
            tags = tags if isinstance(tags,list) else [tags]
            signals = [v for v in [row.get("id"),row.get("title"),row.get("role"),row.get("kind"),*tags] if isinstance(v,str)]
            for key,record in matches:
                roles, history = implied(record["service"],signals)
                roles.update(r for r in signals if r in DOMAINS and record["service"] in DOMAINS[r])
                history |= row.get("role") in ("continueWatching","continueReading","recentlyPlayed","continueListening")
                for role in roles:
                    output["roles"].setdefault(role,[]).append(key)
                for entry in row["items"]:
                    if history:
                        register(entry,None if record["service"] not in ("books","audiobooks") else
                                 "book" if record["service"]=="books" else "audiobook","recently")
                    elif isinstance(entry,dict) and any(entry.get(k) is not None for k in CONSUMPTION_TIMES):
                        register(entry,None,"recently")
    routes = payload.get("responses",payload)
    if name=="bookmate" and isinstance(routes,dict) and (any(k in routes for k in ("recommendations","audio-recommendations"))
            or "mcp" in payload):
        for key,record in table.items():
            if not record["roles"] and not record["history"]:
                output["roles"].setdefault("booksForYou",[]).append(key)
    for key in unique(output["roles"].get("booksForYou",[])):
        record = table[key]
        if record["service"]=="books" and record["items"]:
            group = {"source":record["row"].get("id") or record["title"],"items":record["items"]}
            choices = output["mix"].setdefault("candidates",{}).setdefault("books",[])
            if group not in choices:
                choices.append(group)
    return output


def known_ref(entry, items):
    require(isinstance(entry,dict) and all(isinstance(entry.get(k),str) for k in ("type","id"))
            and identity(entry) in items, "reference does not identify a supplied catalog item")
    return ref(items[identity(entry)])


def dedupe_refs(entries):
    return [dict(zip(("type","id"), key)) for key in unique(identity(entry) for entry in entries)]


def compose(catalog, bindings=None, evidence=None, previous=None):
    """Return the typed Android storefront. Partial role bindings preserve other verified choices."""
    from personal_mix import compose_mix, merge_mix_specs
    if bindings is None:
        bindings = {}
    else:
        require(isinstance(bindings,dict) and {"schemaVersion","ownerUid"} <= bindings.keys() <=
                {"schemaVersion","ownerUid","roles","recently","mix"} and type(bindings["schemaVersion"]) is int
                and bindings["schemaVersion"]==1 and str(bindings["ownerUid"])==str(catalog["ownerUid"]),
                "binding file must identify this export's owner and schema version")
    roles = bindings.get("roles",{})
    require(isinstance(roles,dict) and roles.keys() <= ROLES.keys(),"unrecognized home role")
    evidence = evidence or []
    if isinstance(evidence,dict):
        evidence = [evidence]
    table = sheet_table(catalog)
    private = index(catalog)
    previous = previous or {}
    old_rows = {r["id"]:r for r in previous.get("home",[])}
    missing = {r["id"]:r for r in previous.get("omissions",[])}
    result = {"version":1,"mix":[],"recently":[],"serviceHistory":{},"home":[],"omissions":[]}

    if "mix" in bindings or "mix" not in previous:
        spec = merge_mix_specs([part["mix"] for part in evidence if part.get("mix")],bindings.get("mix"),catalog)
        result["mix"] = compose_mix(catalog,spec=spec)
    else:
        result["mix"] = previous["mix"]
    if not result["mix"]:
        result["omissions"].append({"id":"mix","reason":"no_source_candidates"})

    favorites = []
    recent = []
    for source in evidence:
        favorites.extend(known_ref(entry,private) for entry in source.get("favoriteItems",[]))
        for entry in source.get("recently",[]):
            recent.append({**known_ref(entry,private),**event_fields(entry,canonical=True)})
    for r in table.values():
        if r["history"]:
            recent.extend(({**entry,**event_fields(private[identity(entry)])}
                           for entry in r["items"] if entry["type"] in HISTORY_TYPES))
    if "recently" in bindings:
        require(isinstance(bindings["recently"],list),"recently must be an ordered event list")
        recent = []
        for entry in bindings["recently"]:
            require(isinstance(entry,dict) and entry.keys() <= {"type","id"}|STAMP_FIELDS,"invalid history fields")
            require(entry.get("type") in HISTORY_TYPES,"history must identify consumed media")
            recent.append({**known_ref(entry,private),**event_fields(entry,canonical=True)})
    elif previous and not evidence:
        recent = previous.get("recently",[])
    result["recently"] = refs_sorted(recent)
    result["serviceHistory"] = {svc:[e for e in result["recently"] if domain(e["type"])==svc]
                                for svc in ("cinema","books","music")}
    if not result["recently"]:
        result["omissions"].append({"id":"recently","reason":"source_empty" if any(r["history"] for r in table.values())
                                    or "recently" in bindings else "no_source"})

    for role,title in ROLES.items():
        if role in roles:
            selected = roles[role]
            require(isinstance(selected,list) and all(isinstance(k,str) for k in selected)
                    and len(selected)==len(set(selected)),"each role needs an ordered list of distinct shelf keys")
        elif role in old_rows:
            result["home"].append(old_rows[role])
            continue
        elif missing.get(role,{}).get("reason") == "owner_omitted":
            result["omissions"].append(missing[role])
            continue
        else:
            selected = [k for k,row in table.items() if role in row["roles"]]
            for source in evidence:
                selected.extend(source.get("roles",{}).get(role,[]))
            selected = unique(selected)
            if role == "booksTop" and any(table[k]["service"] != "publicBooks" for k in selected):
                selected = [k for k in selected if table[k]["service"] != "publicBooks"]
            if role in ("cinemaTop","booksTop") and len(selected)>1:
                result["omissions"].append({"id":role,"reason":"ambiguous_chart"})
                continue
        if role in ("cinemaTop","booksTop"):
            require(len(selected)<=1,"choose one ranked source for each monthly chart")
        entries = []
        for key in selected:
            require(key in table and table[key]["service"] in DOMAINS[role],"incompatible or absent source shelf")
            shelf = table[key]
            if shelf["service"]=="publicBooks":
                require(role=="booksTop" and role in shelf["roles"],"public books require an actual monthly chart")
            entries.extend(shelf["items"])
        selected = list(selected)
        if role=="favorites" and role not in roles:
            for event in favorites:
                if event not in entries:
                    entries.append(event)
                    path = "events/" + domain(event["type"]) + "/favorites"
                    if path not in selected:
                        selected.append(path)
        if role=="favorites":
            entries = dedupe_refs(entries)
        ranked = role in ("cinemaTop","booksTop")
        if ranked:
            entries = entries[:10]
        if entries:
            result["home"].append({"id":role,"title":title,"ranked":ranked,"sources":selected,"items":entries})
        else:
            reason = "owner_omitted" if role in roles and not selected else "source_empty" if selected else "no_source"
            result["omissions"].append({"id":role,"reason":reason})
    unresolved = sum(e.get("unresolved",0) for e in evidence)
    if unresolved:
        result["omissions"].append({"id":"sourceReferences","reason":"missing_catalog_metadata","count":unresolved})
    elif "sourceReferences" in missing and not evidence:
        result["omissions"].append(missing["sourceReferences"])
    validate(result,catalog)
    return result


def validate(storefront, catalog):
    """Check source membership, type, order, progress and references in a portable pack."""
    from personal_mix import validate_mix
    require(isinstance(storefront,dict) and set(storefront)=={"version","mix","recently","home","serviceHistory","omissions"}
            and type(storefront["version"]) is int and storefront["version"]==1,"invalid storefront version or fields")
    validate_mix(storefront["mix"],catalog)
    owner = index(catalog)
    all_items = index(catalog,public=True)
    table = sheet_table(catalog)
    history = storefront["recently"]
    require(isinstance(history,list),"expected recently array")
    for e in history:
        require(isinstance(e,dict) and e.keys() <= {"type","id"}|STAMP_FIELDS and e.get("type") in HISTORY_TYPES,
                "invalid history event")
        known_ref(e,owner)
        require({**ref(e),**event_fields(e,canonical=True)}==e,"non-canonical history metadata")
    require(refs_sorted(history)==history,"history must have unique, chronological entries")
    require(storefront["serviceHistory"]=={svc:[e for e in history if domain(e["type"])==svc]
            for svc in ("cinema","books","music")},"service history differs from the source events")
    home = storefront["home"]
    require(isinstance(home,list),"expected home blocks")
    seen = []
    for row in home:
        require(isinstance(row,dict) and set(row)=={"id","title","ranked","sources","items"},"invalid home block fields")
        role = row["id"]
        require(role in ROLES and row["title"]==ROLES[role] and type(row["ranked"]) is bool
                and row["ranked"]==(role in ("cinemaTop","booksTop")),"invalid block role or rank")
        seen.append(role)
        sources = row["sources"]
        require(isinstance(sources,list) and sources and all(isinstance(k,str) for k in sources)
                and len(set(sources))==len(sources),"invalid shelf provenance")
        require(not row["ranked"] or len(sources)==1,"multiple sources cannot define a single chart")
        shelf_items = []
        events = set()
        for key in sources:
            if key in table:
                require(table[key]["service"] in DOMAINS[role],"incorrect service for this role")
                if table[key]["service"]=="publicBooks":
                    require(role in table[key]["roles"],"public shelf lacks monthly ranking evidence")
                shelf_items.extend(table[key]["items"])
            else:
                require(role=="favorites" and key in {"events/cinema/favorites","events/music/favorites","events/books/favorites"},
                        "unknown home shelf source")
                events.add(key.split("/")[1])
        refs = row["items"]
        require(isinstance(refs,list) and refs,"empty home block")
        for item in refs:
            require(isinstance(item,dict) and set(item)=={"type","id"},"invalid tile reference")
            known_ref(item,all_items)
        if role=="favorites":
            expected = dedupe_refs(shelf_items)
            require(refs[:len(expected)]==expected and all(identity(e) in owner and domain(e["type"]) in events
                    for e in refs[len(expected):]) and len(set(map(identity,refs)))==len(refs),"invalid favorite membership")
        else:
            expected = shelf_items[:10] if row["ranked"] else shelf_items
            require(refs==expected,"block order or membership differs from source")
    require(seen==[r for r in ROLES if r in seen],"incorrect home block sequence")
    omissions = storefront["omissions"]
    require(isinstance(omissions,list),"expected coverage records")
    absent = set()
    for entry in omissions:
        require(isinstance(entry,dict) and isinstance(entry.get("id"),str) and entry["id"] not in absent,
                "invalid omission record")
        name = entry["id"]
        if name=="sourceReferences":
            require(set(entry)=={"id","reason","count"} and entry["reason"]=="missing_catalog_metadata" and
                    type(entry["count"]) is int and entry["count"]>0,"invalid source reference count")
        else:
            require(set(entry)=={"id","reason"} and entry["reason"] in
                    {"no_source","source_empty","no_source_candidates","ambiguous_chart","owner_omitted"},"invalid omission reason")
        absent.add(name)
    expected = set(ROLES)-set(seen)
    if not history:
        expected.add("recently")
    if not storefront["mix"]:
        expected.add("mix")
    require(absent-{"sourceReferences"}==expected,"omissions do not match visible blocks")
