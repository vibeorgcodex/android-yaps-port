#!/usr/bin/env python3
"""Package anonymous, ordered Bookmate showcase placements and their actual artwork for Android."""
import argparse
import fcntl
import json
import os
import re
import tempfile
from pathlib import Path
from urllib.parse import parse_qsl, urlsplit

from personal_assets import AssetError, AssetUnavailable, PersonalAssets


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def https(value):
    if not isinstance(value, str) or not value.startswith("https://"):
        return ""
    url = urlsplit(value)
    parameters=parse_qsl(url.query, keep_blank_values=True)
    if any(k.lower() not in {"w","h","width","height","size","quality","format","fit","crop","dpr"} for k,_ in parameters):
        return ""
    return value if url.hostname and not url.username and not url.password and not url.fragment else ""


def strings(values):
    return [s.strip() for s in values if isinstance(s,str) and s.strip()] if isinstance(values,list) else []


def rows(export):
    coverage = read(export / "coverage.json")
    if coverage.get("mode") != "anonymous" or coverage.get("language") != "ru":
        raise ValueError("Expected a Russian anonymous showcase export")
    resources = {(r["type"],str(r["uuid"])): r for r in read(export / "resources.json")}
    items, shelves = {}, []
    for section in read(export / "sections.json"):
        place = section.get("showcase")
        if not isinstance(place,list) or len(place)!=3 or place[0]!="ru":
            continue
        keys = []
        for placement in section["placements"]:
            def ref(obj):
                return resources.get((obj.get("type"),str(obj.get("uuid"))))
            row = ref(placement)
            if row and row["type"] == "post_v6":
                row = ref(row.get("resource") or {})
            if not row or row["type"] not in ("book","audiobook") or not row.get("title"):
                continue
            uid = str(row["uuid"])
            if not re.fullmatch(r"[A-Za-z0-9_-]{1,160}",uid):
                raise ValueError("Invalid Bookmate resource UUID")
            kind = row["type"]
            key = kind + ":bookmate-" + uid
            keys.append(key)
            if key in items:
                continue
            raw = row.get("raw") or {}
            authors = strings(row.get("authors"))
            url = https(raw.get("url")) or https(raw.get("web_url")) or https(raw.get("html_url"))
            if url:
                link = urlsplit(url)
                url = (link._replace(query="", fragment="").geturl() if link.netloc in
                       ("books.yandex.ru", "bookmate.ru", "www.bookmate.ru", "bookmate.com", "www.bookmate.com") else "")
            item = {"type":kind, "id":"bookmate-"+uid, "title":row["title"], "authors":authors,
                    "readers":strings(row.get("readers")), "subtitle":", ".join(authors),
                    "description":row.get("description") or "", "image":https(row.get("cover")), "url":url}
            if row.get("age") is not None:
                item["age"]=str(row["age"])
            items[key] = item
        if keys and section.get("title"):
            identifier=next((v for v in (section.get("uuid"),section.get("slug"),section.get("id")) if v is not None and str(v)),None)
            if identifier is None:
                raise ValueError("Section has no provider identity")
            shelves.append({"title":section["title"],"showcase":place,"section":str(identifier),"items":keys})
    if not shelves:
        raise ValueError("No titled public book or audiobook shelf was captured")
    status={"complete":coverage.get("complete") is True,
            "reasons":strings(coverage.get("reasons") or coverage.get("incomplete_reasons"))}
    finished=coverage.get("finished") or coverage.get("finishedAt") or coverage.get("finished_at") or coverage.get("ended_at") or coverage.get("finished")
    if isinstance(finished,str):
        status["finishedAt"]=finished
    return {"schemaVersion":1,"mode":"anonymous","language":"ru","coverage":status,
            "items":list(items.values()),"shelves":shelves}


def package(export, output, cover_map=None, fetch=False):
    snapshot=rows(export)
    mapping=read(cover_map) if cover_map else {}
    if not isinstance(mapping,dict):
        raise ValueError("Expected an object mapping public cover URLs to relative image files")
    output.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as temporary:
        stage=Path(temporary)
        store=PersonalAssets(stage, max_bytes=12*1024*1024)
        resolved={}
        for item in snapshot["items"]:
            url=item["image"]
            if not url: continue
            if url not in resolved:
                if url in mapping:
                    value=mapping[url]
                    if not isinstance(value,str) or urlsplit(value).scheme:
                        raise ValueError("Cover-map entries must reference downloaded local files")
                    uri=store.materialize(value,"image",cover_map.parent)
                elif fetch:
                    try:
                        uri=store.materialize(url,"image",None)
                    except (AssetError,AssetUnavailable):
                        uri=""
                else: uri=""
                resolved[url] = uri.replace("asset:///personal/assets/","asset:///public_books/covers/") if uri else url
            item["image"]=resolved[url]
        # Publish images before their catalogue. Existing readers see one complete version.
        target=output/"public_books"
        target.mkdir(exist_ok=True)
        folders=target/"covers"
        folders.mkdir(exist_ok=True)
        with (output.parent/("."+output.name+"-public-books.lock")).open("ab") as lock:
            fcntl.flock(lock,fcntl.LOCK_EX)
            for image in store.directory.iterdir():
                if not re.fullmatch(r"[0-9a-f]{64}\.(jpg|png|webp)",image.name):
                    raise ValueError("Unsupported Android cover format")
                os.replace(image,folders/image.name)
            catalog=stage/"catalog.json"
            catalog.write_text(json.dumps(snapshot,ensure_ascii=False,separators=(",",":"))+"\n",encoding="utf-8")
            os.replace(catalog,target/"catalog.json")
            # Source sets select the files referenced in this snapshot. Old content-addressed
            # images can remain available to a concurrent build that started on the old version.
    return {"items":len(snapshot["items"]),"shelves":len(snapshot["shelves"]),
            "coversDownloaded":sum(v.startswith("asset:///") for v in resolved.values()),
            "coversRemoteOnly":sum(v.startswith("https://") for v in resolved.values()),"coverage":snapshot["coverage"]}


if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("--export",required=True,type=Path)
    p.add_argument("--output",required=True,type=Path)
    p.add_argument("--cover-map",type=Path)
    p.add_argument("--fetch-covers",action="store_true")
    args=p.parse_args()
    try:
        print(json.dumps(package(args.export,args.output,args.cover_map,args.fetch_covers),ensure_ascii=False))
    except (ValueError,KeyError,OSError,AssetError) as error:
        p.exit(1,f"{error}\n")
