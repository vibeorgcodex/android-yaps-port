#!/usr/bin/env python3
"""Verify an installable APK, including its embedded assets and update compatibility."""
import argparse
import hashlib
import json
import re
import subprocess
from pathlib import Path
from zipfile import ZIP_STORED, ZipFile

root = Path(__file__).resolve().parents[1]
p = argparse.ArgumentParser(description=__doc__)
p.add_argument("apk", type=Path)
p.add_argument("--package", choices=("org.vibeorg.yaps", "org.vibeorg.yaps.demo.plus", "org.vibeorg.yaps.demo.likes"), default="org.vibeorg.yaps")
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
assets = root / "app/src/main/assets"
with ZipFile(args.apk) as z:
    report["dex_sha256"] = {name: hashlib.sha256(z.read(name)).hexdigest()
                            for name in z.namelist() if re.fullmatch(r"classes(?:[0-9]+)?\.dex", name)}
    if not report["dex_sha256"]:
        raise ValueError("No DEX program found in APK")
    installed = {n[7:] for n in z.namelist() if n.startswith("assets/") and not n.endswith("/")}
    source = {p.relative_to(assets).as_posix() for p in assets.rglob("*") if p.is_file()}
    if installed != source:
        raise ValueError("Asset paths differ: " + repr(installed ^ source))
    for name in installed:
        member = "assets/" + name
        if z.read(member) != (assets / name).read_bytes():
            raise ValueError("Packaged bytes differ: " + name)
        if name.endswith((".m4a", ".mp4")) and z.getinfo(member).compress_type != ZIP_STORED:
            raise ValueError("Media must be seekable through AssetFileDescriptor: " + name)
report.update(packaged_assets_verified=len(installed), zipaligned=True,
              bytes=args.apk.stat().st_size, apk_sha256=hashlib.sha256(args.apk.read_bytes()).hexdigest())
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
