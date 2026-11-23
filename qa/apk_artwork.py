"""Resolve stock image aliases when inspecting an existing APK (including older releases)."""
from pathlib import Path
from collections import Counter
import hashlib
import json
import re
import os
import shutil
import subprocess

ROOT = Path(__file__).resolve().parents[1]


def asset_aliases(archive):
    name = "assets/stock_artwork.tsv"
    if name not in archive.namelist():
        return {}
    return dict(line.split("\t") for line in archive.read(name).decode("utf-8").splitlines())


def verify_images(archive, aapt2=None):
    if aapt2 is None:
        sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
        toolchain = Path(os.environ.get("YAPS_ANDROID_TOOLCHAIN", "/workspace/.android-yaps-toolchain"))
        aapt2 = shutil.which("aapt2") or (Path(sdk) if sdk else toolchain/"sdk")/"build-tools/36.0.0/aapt2"
    table = subprocess.check_output([aapt2, "dump", "resources", archive.filename], text=True, errors="replace")

    rows = json.loads((ROOT/"app/stock-artwork/manifest.json").read_text())["items"]
    actual = set(archive.namelist())
    aliases = asset_aliases(archive)
    expected = {r["logical"][7:]:r["packaged"][7:] for r in rows if r["logical"].startswith("assets/") and r["logical"]!=r["packaged"]}
    if aliases != expected:
        raise ValueError("Logical Android image aliases disagree with the approved manifest")
    digests = {}
    for r in rows:
        logical, physical = r["logical"], r["packaged"]
        if logical.startswith("res/"):
            name = re.escape(Path(physical).stem)
            match = re.search(r"(?m)^\s*resource \S+ drawable/" + name + r"\n\s*\(nodpi\) \(file\) (res/[^\s]+)", table)
            if not match: raise ValueError("Missing Android drawable: "+physical)
            physical = match[1]
        elif logical != physical and logical in actual:
            raise ValueError("APK contains both original and derivative: "+logical)
        if physical not in digests:
            payload = archive.read(physical)
            digests[physical] = hashlib.sha256(payload).hexdigest(), len(payload)
        if digests[physical] != (r["output_sha256"],r["output_bytes"]):
            raise ValueError("Unexpected encoded image at "+physical)
    return {"logical_rasters":len(rows), "physical_rasters":len(digests),
            "logical_original_bytes":sum(r["source_bytes"] for r in rows),
            "packed_raster_bytes":sum(n for _,n in digests.values()),
            "alias_count":len(aliases),"encodings":dict(Counter(r["encoding"] for r in rows)),
            "min_ssim":min(r["ssim"] for r in rows),"max_alpha_error":max(r["alpha_max_error"] for r in rows)}
