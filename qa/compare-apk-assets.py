#!/usr/bin/env python3
"""Compare the actual packaged asset bytes and storage methods of two signed Android APKs."""

import argparse
import hashlib
import json
from pathlib import Path
import zipfile


def archive_files(path):
    assets = {}
    with zipfile.ZipFile(path) as archive:
        for entry in archive.infolist():
            if not entry.filename.startswith("assets/") or entry.is_dir():
                continue
            if entry.filename in assets:
                raise ValueError(f"{path}: duplicate asset {entry.filename}")
            with archive.open(entry) as stream:
                digest = hashlib.sha256()
                for chunk in iter(lambda: stream.read(256 * 1024), b""):
                    digest.update(chunk)
            assets[entry.filename] = {"sha256": digest.hexdigest(), "bytes": entry.file_size,
                                      "compression_method": entry.compress_type}
    if not assets:
        raise ValueError(f"{path}: no assets in package")
    return assets


def inventory_digest(assets):
    table = json.dumps(assets, sort_keys=True, separators=(",", ":")).encode()
    return hashlib.sha256(table).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", type=Path)
    parser.add_argument("after", type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    old = archive_files(args.before)
    new = archive_files(args.after)
    changed = {}
    for name in sorted(old.keys() | new.keys()):
        if old.get(name) != new.get(name):
            changed[name] = {"before": old.get(name), "after": new.get(name)}
    report = {"schema_version": 1, "before_apk_sha256": hashlib.sha256(args.before.read_bytes()).hexdigest(),
              "after_apk_sha256": hashlib.sha256(args.after.read_bytes()).hexdigest(),
              "before_asset_count": len(old), "after_asset_count": len(new),
              "before_inventory_sha256": inventory_digest(old), "after_inventory_sha256": inventory_digest(new),
              "identical_entries": len(old.keys() | new.keys()) - len(changed),
              "differences": changed}
    args.output.write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n")
    print(f"{len(old)} → {len(new)} packaged assets, {len(changed)} differences")


if __name__ == "__main__":
    main()
