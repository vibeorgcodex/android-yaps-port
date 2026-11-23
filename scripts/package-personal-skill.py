#!/usr/bin/env python3
"""Publish or check the standalone skill ZIP, using only its three release files."""
import argparse
import io
import os
from pathlib import Path
import tempfile
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parents[1]
SKILL = ROOT / ".agents/skills/personal-android-build"
RELEASE_FILES = ("SKILL.md", "references/viewers.md", "scripts/run.py")
ARCHIVE = ROOT / "distribution/personal-android-build-skill.zip"


def archive_bytes():
    result = io.BytesIO()
    with ZipFile(result, "w") as archive:
        for relative in RELEASE_FILES:
            entry = ZipInfo(f"{SKILL.name}/{relative}", date_time=(2026, 1, 1, 0, 0, 0))
            entry.compress_type = ZIP_DEFLATED
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            archive.writestr(entry, (SKILL / relative).read_bytes())
    return result.getvalue()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    data = archive_bytes()
    if args.check:
        if ARCHIVE.read_bytes() != data:
            parser.exit(1, "Update the skill download using scripts/package-personal-skill.py\n")
    else:
        with tempfile.NamedTemporaryFile(dir=ARCHIVE.parent, delete=False) as stream:
            stream.write(data)
            stage = Path(stream.name)
        try:
            os.replace(stage, ARCHIVE)
        finally:
            stage.unlink(missing_ok=True)


if __name__ == "__main__":
    main()
