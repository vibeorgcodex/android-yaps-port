#!/usr/bin/env python3
"""Verify an installable APK, including its embedded assets and update compatibility."""
import argparse
import hashlib
import json
import re
import subprocess
import sys
import tempfile
from apk_artwork import verify_images
from pathlib import Path
from zipfile import ZIP_STORED, ZipFile

root = Path(__file__).resolve().parents[1]
p = argparse.ArgumentParser(description=__doc__)
p.add_argument("apk", type=Path)
p.add_argument("--package", default="org.vibeorg.yaps")
p.add_argument("--personal-assets", type=Path, help="separate asset root used to build this personal APK")
p.add_argument("--public-books-assets", type=Path, help="asset root used to build the three public storefront APKs")
p.add_argument("--previous", type=Path, help="APK to update in place")
p.add_argument("--tools", required=True, type=Path, help="Android SDK Build Tools directory")
p.add_argument("--output", type=Path)
args = p.parse_args()


def inspect(apk):
    badging = subprocess.check_output([args.tools / "aapt", "dump", "badging", apk], text=True)
    signature = subprocess.check_output([args.tools / "apksigner", "verify", "--verbose", "--print-certs", apk], text=True)

    def field(pattern, src):
        match = re.search(pattern, src, flags=re.MULTILINE)
        if not match:
            raise ValueError("Missing APK metadata: " + pattern)
        return match.group(1)

    package = field(r"^package: name='([^']+)'", badging)
    return dict(
        package=package, version_name=field(r"versionName='([^']+)'", badging),
        version_code=int(field(r"versionCode='(\d+)'", badging)),
        min_api=int(field(r"^sdkVersion:'(\d+)'", badging)), target_api=int(field(r"^targetSdkVersion:'(\d+)'", badging)),
        signer_sha256=field(r"^Signer #1 certificate SHA-256 digest: ([0-9a-f]{64})$", signature),
        signature_v2=field(r"^Verified using v2 scheme [^:]+: (true|false)", signature) == "true",
    )


report = inspect(args.apk)
if not report["signature_v2"] or report["package"] != args.package:
    raise SystemExit("Unexpected signature scheme or package")
subprocess.run([args.tools / "zipalign", "-c", "4", args.apk], check=True)
with tempfile.TemporaryDirectory() as scratch, ZipFile(args.apk) as z:
    if report["version_code"] >= 16:
        staged = Path(scratch) / "stock"
        subprocess.run([sys.executable,root / "scripts/stage-stock-artwork.py","--output",staged],check=True)
        assets = staged / "assets"
        report["stock_artwork"] = verify_images(z, args.tools / "aapt2")
    else:
        assets = root / "app/src/main/assets"
    report["dex_sha256"] = {name: hashlib.sha256(z.read(name)).hexdigest()
                            for name in z.namelist() if re.fullmatch(r"classes(?:[0-9]+)?\.dex", name)}
    if not report["dex_sha256"]:
        raise ValueError("No DEX program found in APK")
    installed = {n[7:] for n in z.namelist() if n.startswith("assets/") and not n.endswith("/")}
    source = {p.relative_to(assets).as_posix(): p for p in assets.rglob("*") if p.is_file()}
    if args.public_books_assets:
        if args.personal_assets:
            raise ValueError("Public preset and personal snapshot are separate build variants")
        public = args.public_books_assets / "public_books"
        meta = json.loads((public / "catalog.json").read_bytes())
        if meta.get("mode") != "anonymous" or not (meta.get("shelves") or meta.get("editorial", {}).get("showcases")):
            raise ValueError("Missing anonymous public book shelves")
        source["public_books/catalog.json"] = public / "catalog.json"
        for item in meta["items"]:
            cover = item.get("image", "")
            if cover.startswith("asset:"):
                key = cover.removeprefix("asset:///")
                match = re.fullmatch(r"public_books/covers/([a-f0-9]{64})\.(jpg|webp|png)", key)
                if not match:
                    raise ValueError("Unexpected public book cover address")
                path = args.public_books_assets / key
                with path.open("rb") as cover_file:
                    if hashlib.file_digest(cover_file, "sha256").hexdigest() != match[1]:
                        raise ValueError("Public book cover hash mismatch")
                source[key] = path
    if args.personal_assets:
        extra = args.personal_assets / "personal"
        profile = json.loads((extra / "catalog.json").read_text())
        owner = hashlib.sha256(profile["ownerUid"].encode()).hexdigest()[:16]
        if args.package != "org.vibeorg.yaps.personal.u" + owner:
            raise ValueError("Personal package does not match the catalog owner")
        for path in extra.rglob("*"):
            if path.is_file():
                source[path.relative_to(args.personal_assets).as_posix()] = path
    # AGP generates ART profiles for dependencies that ship a baseline profile.
    profiles = {"dexopt/baseline.prof": b"pro\0", "dexopt/baseline.profm": b"prm\0"}
    if installed.intersection(profiles):
        if not profiles.keys() <= installed or profiles.keys() & source.keys():
            raise ValueError("Incomplete or reserved Android baseline profile pair")
        for name, magic in profiles.items():
            with z.open("assets/" + name) as profile:
                if profile.read(4) != magic:
                    raise ValueError("Invalid Android baseline profile: " + name)
        installed.difference_update(profiles)
        report["baseline_profiles"] = sorted(profiles)
    if installed != source.keys():
        raise ValueError("Asset paths differ: " + repr(installed ^ source.keys()))
    for name in installed:
        member = "assets/" + name
        with z.open(member) as actual, source[name].open("rb") as expected:
            while chunk := expected.read(1024 * 1024):
                if actual.read(len(chunk)) != chunk:
                    raise ValueError("Packaged bytes differ: " + name)
            if actual.read(1):
                raise ValueError("Unexpected trailing bytes: " + name)
        if name.endswith((".m4a", ".mp4", ".mp3", ".aac", ".ogg", ".opus", ".flac", ".wav", ".webm", ".mkv", ".ts", ".mpg", ".amr", ".avi", ".ac3", ".eac3", ".3gp", ".3g2")) and z.getinfo(member).compress_type != ZIP_STORED:
            raise ValueError("Media must be seekable through AssetFileDescriptor: " + name)
with args.apk.open("rb") as stream:
    apk_sha256 = hashlib.file_digest(stream, "sha256").hexdigest()
report.update(packaged_assets_verified=len(installed), zipaligned=True,
              bytes=args.apk.stat().st_size, apk_sha256=apk_sha256)
if args.previous:
    previous = inspect(args.previous)
    if any(report[k] != previous[k] for k in ("package", "signer_sha256")) or previous["version_code"] >= report["version_code"]:
        raise ValueError("Previous APK cannot be upgraded in place")
    report.update(previous_version=previous["version_name"], bytes_previous=args.previous.stat().st_size,
                  delta_bytes=report["bytes"] - args.previous.stat().st_size)
content = json.dumps(report, indent=2) + "\n"
if args.output:
    args.output.write_text(content)
print(content, end="")
