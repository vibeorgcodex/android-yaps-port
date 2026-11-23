#!/usr/bin/env python3
"""Stage checked-in stock rasters and unchanged application data. Only the Python standard library is required."""
import argparse
import hashlib
import json
import os
import shutil
import tempfile
from pathlib import Path, PurePosixPath
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "app/src/main"
BUNDLE = ROOT / "app/stock-artwork"


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def safe_name(value):
    path = PurePosixPath(value)
    if path.is_absolute() or ".." in path.parts or not path.parts or path.parts[0] not in {"assets", "res"}:
        raise ValueError("Invalid stock image path: " + value)
    return value


def link(source, destination):
    try:
        os.link(source, destination)
    except OSError:
        shutil.copyfile(source, destination)


def stage(output):
    data = json.loads((BUNDLE / "manifest.json").read_text())
    if data["version"] != 1:
        raise ValueError("Unknown stock artwork manifest version")
    known = {safe_name(row["logical"]): row for row in data["items"]}
    if len(known) != len(data["items"]):
        raise ValueError("Duplicate logical artwork path")
    destinations = {}
    aliases = {}
    remaining = set(known)
    written_payloads = set()
    output.parent.mkdir(parents=True, exist_ok=True)
    if output.exists() and not (output / ".stock-stage").is_file() and any(output.iterdir()):
        raise ValueError("Destination already contains unrelated files")
    with tempfile.TemporaryDirectory(dir=output.parent) as temp, ZipFile(BUNDLE / "images.zip") as payloads:
        fresh = Path(temp)/"output"
        fresh.mkdir()
        for group in ("assets", "res"):
            for source in sorted((MAIN/group).rglob("*")):
                if not source.is_file():
                    continue
                name = source.relative_to(MAIN).as_posix()
                row = known.get(name)
                if not row:
                    nine_patch = group == "res" and source.name.lower().endswith(".9.png")
                    if not nine_patch and source.suffix.lower() in {".jpg", ".jpeg", ".png", ".webp", ".bmp", ".gif", ".avif"}:
                        raise ValueError("Run scripts/generate-stock-artwork.py for new image: " + name)
                    target = fresh / name
                    if target.exists(): raise ValueError("Stock path collision: "+name)
                    target.parent.mkdir(parents=True,exist_ok=True)
                    link(source,target)
                    continue
                remaining.remove(name)
                if source.stat().st_size != row["source_bytes"] or digest(source) != row["source_sha256"]:
                    raise ValueError("Regenerate stale Android artwork: "+name)
                physical = safe_name(row["packaged"])
                if physical.split("/",1)[0] != group: raise ValueError("Invalid asset group")
                if group == "assets" and name != physical: aliases[name[7:]] = physical[7:]
                old = destinations.get(physical)
                if old is not None:
                    if old != row["output_sha256"]: raise ValueError("Conflicting output: "+physical)
                    continue
                target = fresh / physical
                if target.exists(): raise ValueError("Stock image path collides with a resource: "+physical)
                target.parent.mkdir(parents=True,exist_ok=True)
                if row["encoding"] == "original":
                    link(source,target)
                else:
                    packed = row["output_sha256"] + target.suffix
                    with payloads.open(packed) as original, target.open("wb") as dest:
                        shutil.copyfileobj(original,dest)
                    written_payloads.add(packed)
                if target.stat().st_size!=row["output_bytes"] or digest(target)!=row["output_sha256"]:
                    raise ValueError("Incorrect packaged payload: "+physical)
                destinations[physical] = row["output_sha256"]
        if remaining or set(payloads.namelist())!=written_payloads:
            raise ValueError("Stock pack contains stale inputs or unreferenced images")
        alias_file = fresh / "assets/stock_artwork.tsv"
        alias_file.write_text("".join(key+"\t"+value+"\n" for key,value in sorted(aliases.items())),encoding="utf-8")
        (fresh/".stock-stage").touch()
        if output.exists(): shutil.rmtree(output)
        fresh.rename(output)


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output",type=Path,required=True)
    args=parser.parse_args()
    stage(args.output.resolve())
