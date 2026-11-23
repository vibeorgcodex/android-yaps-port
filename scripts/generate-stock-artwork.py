#!/usr/bin/env python3
"""Regenerate checked-in delivery images from the unmodified Android reference assets."""
import argparse
import collections
import concurrent.futures
import hashlib
import json
import tempfile
from pathlib import Path
from zipfile import ZIP_STORED, ZipFile, ZipInfo

from PIL import Image
from android_artwork import optimize_image

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "app/src/main"
EXT = {".bmp", ".jpeg", ".jpg", ".png", ".webp", ".gif", ".avif"}


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def encode(job):
    source, target = job
    result = optimize_image(source, target)
    with Image.open(source) as image:
        width, height = image.size
    return {"ext": result.ext, "encoding": result.encoding, "source_bytes": result.source_bytes,
            "output_bytes": result.output_bytes, "ssim": round(result.ssim, 8),
            "alpha_max_error": result.alpha_max_error, "width": width, "height": height,
            "output_sha256": digest(target)}


def generate(destination, workers):
    # AAPT compiles the one-pixel stretch markers in a native nine-patch.
    files = sorted(p for group in ("assets", "res") for p in (MAIN/group).rglob("*")
                   if p.is_file() and p.suffix.lower() in EXT
                   and not (group == "res" and p.name.lower().endswith(".9.png")))
    digests = {p: digest(p) for p in files}
    sources = {sha: p for p, sha in digests.items()}
    destination.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=destination) as tmp:
        stage = Path(tmp)
        # Measure larger files first. Each source is encoded once even when several keys share pixels.
        keys = sorted(sources, key=lambda sha: -sources[sha].stat().st_size)
        with concurrent.futures.ProcessPoolExecutor(max_workers=workers) as pool:
            results = dict(zip(keys, pool.map(encode, [(sources[sha],stage/sha) for sha in keys])))
        amounts = collections.Counter(results[digests[p]]["output_sha256"] for p in files if MAIN/"assets" in p.parents)
        rows, payloads = [], {}
        for p in files:
            sha = digests[p]
            logical = p.relative_to(MAIN).as_posix()
            meta = results[sha].copy()
            extension = meta.pop("ext")
            packed_sha = meta["output_sha256"]
            if logical.startswith("assets/") and (meta["encoding"] != "original" or amounts[packed_sha] > 1
                    or extension != p.suffix[1:].lower().replace("jpeg","jpg")):
                physical = "assets/stock_artwork/" + packed_sha + "." + extension
            elif logical.startswith("res/") and meta["encoding"] != "original":
                physical = Path(logical).with_suffix("."+extension).as_posix()
            else:
                physical = logical
            if meta["encoding"] != "original":
                payloads[packed_sha+"."+extension] = stage/sha
            rows.append({"logical": logical, "packaged": physical, "source_sha256": sha, **meta})
        with ZipFile(stage/"images.zip", "w", compression=ZIP_STORED) as archive:
            for name,file in sorted(payloads.items()):
                info = ZipInfo(name,(1980,1,1,0,0,0))
                info.external_attr = 0o100644 << 16
                archive.writestr(info,file.read_bytes())
        (stage/"manifest.json").write_text(json.dumps({"version":1,"items":rows},ensure_ascii=False,
                                            separators=(",",":"))+"\n",encoding="utf-8")
        for name in ("images.zip","manifest.json"):
            (stage/name).replace(destination/name)
    unique = {row["packaged"]:row["output_bytes"] for row in rows}
    print(json.dumps({"images":len(rows),"optimized":sum(r["encoding"]!="original" for r in rows),
          "unique_packaged":len(unique),"source_bytes":sum(r["source_bytes"] for r in rows),"packaged_bytes":sum(unique.values())}))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output",type=Path,default=ROOT/"app/stock-artwork")
    parser.add_argument("--workers",type=int,default=2)
    args = parser.parse_args()
    generate(args.output, max(1,args.workers))
