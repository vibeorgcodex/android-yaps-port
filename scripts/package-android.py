#!/usr/bin/env python3
"""Validate and copy the three signed universal releases produced by :app:assembleRelease."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
VARIANTS = {
    "standard": ("org.vibeorg.yaps", ""),
    "demoPlus": ("org.vibeorg.yaps.demo.plus", "-Demo-Plus"),
    "demoLikes": ("org.vibeorg.yaps.demo.likes", "-Demo-Likes"),
}


def build_tools(path):
    if path:
        return path
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not sdk:
        sdk = Path(os.environ.get("YAPS_ANDROID_TOOLCHAIN", ROOT / ".android/toolchain")) / "sdk"
    return Path(sdk) / "build-tools" / "36.0.0"


def package(args):
    gradle = (ROOT / "app/build.gradle").read_text()
    version = re.search(r"^\s*versionName ['\"]([\d.]+)['\"]", gradle, re.MULTILINE).group(1)
    code = int(re.search(r"^\s*versionCode (\d+)", gradle, re.MULTILINE).group(1))
    tools = build_tools(args.tools)
    args.output.mkdir(parents=True, exist_ok=True)
    reports = {}
    build_dir = ROOT / "app/build"
    extra = []
    if args.public_books_assets:
        stage_root = args.public_books_assets.resolve(strict=True)
        digest = hashlib.sha256((stage_root / "public_books/catalog.json").read_bytes()).hexdigest()
        build_dir = build_dir / "public-books" / digest
        extra = ["--public-books-assets", str(stage_root)]
    with tempfile.TemporaryDirectory(dir=args.output, prefix=".package-") as staging:
        stage = Path(staging)
        for flavor, (application, suffix) in VARIANTS.items():
            folder = build_dir / "outputs/apk" / flavor / "release"
            metadata = json.loads((folder / "output-metadata.json").read_text())
            if metadata["applicationId"] != application or metadata["variantName"] != flavor + "Release":
                raise ValueError(f"Unexpected application or variant in {folder}")
            elements = metadata["elements"]
            if len(elements) != 1 or elements[0].get("filters") or elements[0]["type"] != "SINGLE":
                raise ValueError(f"Expected one universal APK in {folder}")
            element = elements[0]
            filename = element["outputFile"]
            if element["versionName"] != version or element["versionCode"] != code or filename != Path(filename).name:
                raise ValueError(f"Invalid release metadata in {folder}")
            target = stage / f"ProtoPlus-Android-{version}{suffix}.apk"
            shutil.copyfile(folder / filename, target)
            verified = subprocess.check_output([sys.executable, ROOT / "qa/verify-release.py", target,
                                               "--tools", tools, "--package", application, *extra], text=True)
            report = json.loads(verified)
            if (report["version_name"], report["version_code"]) != (version, code):
                raise ValueError(f"Manifest disagrees with Gradle for {application}")
            (stage / (target.name + ".sha256")).write_text(f"{report['apk_sha256']}  {target.name}\n")
            reports[flavor] = report
        if len({report["signer_sha256"] for report in reports.values()}) != 1:
            raise ValueError("Different signing certificates among the three releases")
        if any(report["dex_sha256"] != reports["standard"]["dex_sha256"] for report in reports.values()):
            raise ValueError("The three presets must ship the same program")
        for path in sorted(stage.iterdir()):
            path.replace(args.output / path.name)
    if args.report:
        args.report.write_text(json.dumps(reports, indent=2) + "\n")
    for flavor, (_, suffix) in VARIANTS.items():
        print(f"{args.output}/ProtoPlus-Android-{version}{suffix}.apk  {reports[flavor]['apk_sha256']}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=ROOT / "distribution")
    parser.add_argument("--public-books-assets", type=Path, help="the same asset root passed to Gradle -PpublicBooksAssets")
    parser.add_argument("--tools", type=Path, help="Android SDK build-tools directory")
    parser.add_argument("--report", type=Path, help="optional JSON report for CI")
    package(parser.parse_args())
