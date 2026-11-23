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


def official_url(value):
    link=https(value)
    return link if urlsplit(link).hostname in {"books.yandex.ru","bookmate.ru","www.bookmate.ru","bookmate.com","www.bookmate.com"} else ""


def rows(export):
    coverage = read(export / "coverage.json")
    if coverage.get("mode") != "anonymous" or coverage.get("language") != "ru":
        raise ValueError("Expected a Russian anonymous showcase export")
    source = read(export / "resources.json")
    def key(row):
        if not isinstance(row,dict) or not isinstance(row.get("type"),str) or row.get("uuid") is None:
            return None
        kind, uid = row["type"],str(row["uuid"])
        if not re.fullmatch(r"[A-Za-z][A-Za-z0-9_-]{0,63}",kind) or not re.fullmatch(r"[A-Za-z0-9_.-]{1,160}",uid):
            raise ValueError("Invalid Bookmate resource identity")
        return kind+":bookmate-"+uid
    items={}
    for row in source:
        identity=key(row)
        if not identity: continue
        kind=row["type"]
        raw=row.get("raw") or {}
        nested=next((raw[k] for k in ("object",kind,"resource") if isinstance(raw.get(k),dict) and
                     (k!="resource" or kind!="post_v6" or not raw.get("uuid"))),raw)
        authors=strings(row.get("authors"))
        title=row.get("title") or ""
        item={"type":kind,"id":identity.split(":",1)[1],"title":title,"authors":authors,
              "readers":strings(row.get("readers")),"subtitle":", ".join(authors),
              "description":row.get("description") or "","image":https(row.get("cover")),
              "url":next((v for field in (nested,raw) for k in ("url","web_url","html_url") if (v:=official_url(field.get(k)))),"")}
        for field in ("age","publisher","publicationDate","isbn","pages","duration","language"):
            if row.get(field) is not None: item[field]=str(row[field])
        for src,dst in (("isbn","isbn"),("publisher_name","publisher"),("publication_date","publicationDate"),("pages","pages"),
                        ("duration","duration"),("language","language")):
            value=nested.get(src)
            if dst not in item and isinstance(value,(int,str)) and not isinstance(value,bool) and str(value).strip():
                item[dst]=str(value)
        target=key(row.get("resource"))
        if target: item["target"]=target
        members=row.get("members")
        if isinstance(members,list):
            item["members"]=[k for placement in members if (k:=key(placement))]
        if identity in items:raise ValueError("Duplicate typed resource identity")
        items[identity]=item
    for item in items.values():
        if item.get("target") not in items: item.pop("target",None)
        if "members" in item:item["members"]=[k for k in item["members"] if k in items]
    shows,roots,shelves={},[],[]
    def show(identity,title=None):
        if not isinstance(identity,(list,tuple)) or len(identity)!=3 or identity[0]!="ru" or not all(isinstance(k,str) and k for k in identity):
            return None
        return shows.setdefault(tuple(identity),{"key":list(identity),"title":title or "","children":[],"sections":[]})
    navigation=read(export/"navigation.json") if (export/"navigation.json").is_file() else {}
    for node in navigation.get("nodes",[]):show(node.get("showcase"),node.get("title"))
    for edge in navigation.get("edges",[]):
        child=show(edge.get("child"))
        if child is None: continue
        parent=show(edge.get("parent"))
        links=parent["children"] if parent else roots
        if child["key"] not in links:links.append(child["key"])
    for section in read(export / "sections.json"):
        place=section.get("showcase")
        group=show(place)
        if group is None: continue
        identifier=next((v for v in (section.get("uuid"),section.get("slug"),section.get("id"))
                         if v is not None and str(v)),None)
        if identifier is None: raise ValueError("Section has no provider identity")
        ordered=[k if k in items else None for placement in section["placements"] for k in [key(placement)]]
        title=section.get("title") or ""
        full={"section":str(identifier),"title":title,"items":ordered}
        for k in ("slug","section_type","objects_type"):
            if isinstance(section.get(k),str): full[k]=section[k]
        group["sections"].append(full)
        books=[]
        for k in ordered:
            row=items.get(k,{})
            if row.get("type")=="post_v6":
                k=row.get("target")
                row=items.get(k,{})
            if row.get("type") in ("book","audiobook") and row["title"]: books.append(k)
        if books and title:shelves.append({"title":title,"showcase":place,"section":str(identifier),"items":books})
    if not any(any(k for k in s["items"]) for g in shows.values() for s in g["sections"]):
        raise ValueError("No public reading showcase placement was captured")
    if not roots:roots=[g["key"] for g in shows.values()]
    status={"complete":coverage.get("complete") is True,
            "reasons":strings(coverage.get("reasons") or coverage.get("incomplete_reasons"))}
    finished=coverage.get("finishedAt") or coverage.get("finished_at") or coverage.get("ended_at") or coverage.get("finished")
    if isinstance(finished,str):status["finishedAt"]=finished
    return {"schemaVersion":1,"mode":"anonymous","language":"ru","coverage":status,"items":list(items.values()),
            "shelves":shelves,"editorial":{"roots":roots,"showcases":list(shows.values())}}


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
