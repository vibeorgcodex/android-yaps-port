#!/usr/bin/env python3
"""Prepare portable viewer data or build its APK from the published Android release."""
import argparse
import fcntl
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

REPOSITORY = "https://github.com/vibeorgcodex/android-yaps-port.git"
RELEASE = "personal-android-v1.5.11"


def resolve_captures(repo, interpreter, source, work, output, uid, allow_missing):
    from runpy import run_path
    helper = run_path(str(repo / "scripts/personal_capture_inputs.py"))["resolve_captures"]
    return helper(repo, interpreter, source, work, output, uid, allow_missing)


def showcases(repo, interpreter, output, work, har):
    crawl = work / "showcases"
    command = [interpreter, repo / "scripts/fetch-book-showcases.py", "--output", crawl]
    if har:
        command += ["--offline", "--har", har]
    collected = subprocess.run(command, cwd=repo, stdout=subprocess.DEVNULL)
    coverage_file = crawl / "coverage.json"
    coverage = json.loads(coverage_file.read_text()) if coverage_file.is_file() else {
        "mode": "anonymous", "language": "ru", "complete": False, "reasons": ["collection_failed"]
    }
    packed = None
    status = collected.returncode
    target = output / "public_books"
    with (output / ".showcases.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        if status in (0, 2) and coverage.get("counts", {}).get("placements", 0) > 0:
            arguments = [interpreter, repo / "scripts/import-public-books.py", "--export", crawl, "--output", output]
            if har:
                mapping = work / "cover-files" / "map.json"
                captured = subprocess.run([interpreter, repo / "scripts/public_book_har.py", "--har", har,
                                           "--resources", crawl / "resources.json", "--output", mapping], cwd=repo)
                if captured.returncode:
                    status = 1
                    coverage.setdefault("reasons", []).append("invalid_cover_capture")
                arguments += ["--cover-map", mapping]
            else:
                arguments += ["--fetch-covers"]
            if status != 1:
                normalized = subprocess.run(arguments, cwd=repo, capture_output=True, text=True)
                if normalized.returncode == 0:
                    packed = json.loads(normalized.stdout)
                else:
                    status = 2
                    coverage.setdefault("reasons", []).append("no_usable_book_snapshot")
        if packed and packed.get("items", 0) and packed.get("shelves", 0):
            coverage["snapshot"] = {key: packed[key] for key in ("shelves", "items", "coversDownloaded", "coversRemoteOnly")}
            coverage["snapshot"]["written"] = True
            catalog = json.loads((target / "catalog.json").read_bytes())
            absent = sum(1 for item in catalog["items"] if not item.get("image"))
            coverage["snapshot"]["editionsWithoutCover"] = absent
            if absent:
                coverage.setdefault("reasons", []).append("covers_not_supplied")
                status = 2
            if packed["coversRemoteOnly"]:
                coverage.setdefault("reasons", []).append("covers_available_only_by_url")
                status = 2
        else:
            coverage["snapshot"] = {"written": False, "previousRetained": (target / "catalog.json").is_file()}
            if status == 0:
                status = 2
            if not coverage.get("reasons"):
                coverage["reasons"] = ["no_usable_book_snapshot"]
        coverage["collectionComplete"] = coverage.get("complete") is True
        coverage["complete"] = status == 0 and coverage["collectionComplete"]
        report = output / "coverage.json"
        with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=output, delete=False) as pending:
            json.dump(coverage, pending, ensure_ascii=False, indent=2)
            pending.write("\n")
        Path(pending.name).replace(report)
    print(json.dumps({"coverage": str(report), "complete": coverage["complete"],
                      "snapshot": str(target) if coverage["snapshot"]["written"] else None,
                      "result": coverage["snapshot"], "reasons": coverage.get("reasons", [])}, ensure_ascii=False, indent=2))
    return status


def run(args):
    os.umask(0o077)
    source = (args.folder or Path.cwd()).resolve(strict=True) if args.action != "showcases" else None
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True, mode=0o700)
    with tempfile.TemporaryDirectory(prefix="yaps-source-") as tmp:
        if args.checkout:
            repo = args.checkout.resolve(strict=True)
            # An explicit checkout is useful on machines that already have the release.
            ref = subprocess.check_output(["git", "-C", str(repo), "rev-parse", "HEAD"], text=True).strip()
            release = subprocess.check_output(["git", "-C", str(repo), "rev-parse", f"{RELEASE}^{{commit}}"], text=True).strip()
            if ref != release or subprocess.check_output(["git", "-C", str(repo), "status", "--porcelain", "--untracked-files=no"]).strip():
                raise ValueError("The local checkout must be clean and at the published skill release")
        else:
            repo = Path(tmp) / "android"
            subprocess.run(["git", "clone", "--depth=1", "--branch", RELEASE, "--filter=blob:none",
                            "--sparse", REPOSITORY, str(repo)], check=True)
            subprocess.run(["git", "-C", str(repo), "sparse-checkout", "set", "app", "scripts", "qa", "gradle"], check=True)
        env = os.environ.copy()
        if args.action == "build":
            from runpy import run_path
            env = run_path(str(repo / "scripts/personal_android_environment.py"))["build_environment"](repo, env)
        interpreter = sys.executable
        if subprocess.run([interpreter, "-c", "from PIL import Image"], capture_output=True).returncode:
            venv = Path(tmp) / "python"
            subprocess.run([interpreter, "-m", "venv", venv], check=True)
            interpreter = str(venv / "bin/python")
            subprocess.run([interpreter, "-m", "pip", "install", "Pillow"], check=True)
        if args.action == "studio":
            command = [interpreter, repo / "scripts/personal_studio.py", "--folder", source, "--output", output,
                       "--port", str(args.port)]
            if args.enrich_metadata:
                command.append("--enrich-metadata")
            if args.enrichment_budget is not None:
                command.extend(["--enrichment-budget", str(args.enrichment_budget)])
            if args.uid:
                command.extend(["--uid", args.uid])
            if args.public_books:
                command.extend(["--public-books", args.public_books.resolve(strict=True)])
            subprocess.run(command, cwd=repo, env=env, check=True)
            return
        if args.action == "showcases":
            return showcases(repo, interpreter, output, Path(tmp), args.har.resolve() if args.har else None)
        overrides, captured = resolve_captures(repo, interpreter, source, Path(tmp), output, args.uid, args.allow_missing_media)
        command = [interpreter, repo / "scripts/build-personal.py", "--uid", args.uid,
                   "--folder", source, "--output", output, *overrides]
        if getattr(args, "public_books", None):
            command += ["--public-books", args.public_books.resolve(strict=True)]
        packed = source.is_file() and source.suffix.lower() == ".zip" or any(
            (source / path).is_file() for path in ("personal/catalog.json", "assets/personal/catalog.json"))
        if args.enrich_metadata and not packed:
            command.append("--enrich-metadata")
            if args.enrichment_budget is not None:
                command.extend(["--enrichment-budget", str(args.enrichment_budget)])
        if args.action == "prepare":
            command += ["--prepare-only", "--bundle", output / "personal-input.zip"]
        if args.allow_missing_media:
            command += ["--allow-missing-media"]
        if captured is None:
            subprocess.run(command, env=env, cwd=repo, check=True)
            return
        completed = subprocess.run(command, env=env, cwd=repo, text=True, stdout=subprocess.PIPE)
        if completed.returncode:
            raise ValueError("Personal build failed after local capture preparation")
        # Gradle can write progress before the builder's single final JSON report.
        prefix, delimiter, last = completed.stdout.rpartition("\n{")
        payload = delimiter.lstrip() + last if delimiter else completed.stdout
        if prefix.strip():
            print(prefix, file=sys.stderr)
        report = json.loads(payload)
        report["viewer_capture"] = captured
        print(json.dumps(report, ensure_ascii=False, indent=2))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["prepare", "build", "showcases", "studio"])
    parser.add_argument("--folder", type=Path, help="three viewer exports, a prepared directory or a portable ZIP")
    parser.add_argument("--port", type=int, default=0, help="loopback port for studio (default: auto)")
    parser.add_argument("--uid", help="owner identifier exactly as exported")
    parser.add_argument("--output", type=Path, default=Path.cwd() / "build/personal-result")
    parser.add_argument("--enrich-metadata", action="store_true", help="use exact public IDs to fill missing metadata for raw inputs")
    parser.add_argument("--enrichment-budget", type=int, help="maximum public metadata requests for the import, default 32")
    parser.add_argument("--har", type=Path, help="anonymous showcase HAR with response bodies, for offline import")
    parser.add_argument("--checkout", type=Path, help="optional local checkout of the same tagged release")
    parser.add_argument("--public-books", type=Path, help="add a separately downloaded public_books directory to a folder or previously prepared ZIP")
    parser.add_argument("--allow-missing-media", action="store_true", help="explicit partial build")
    args = parser.parse_args()
    if sys.version_info < (3, 11) or os.name != "posix":
        parser.error("Use Python 3.11+ on Linux, WSL2 or macOS")
    if args.enrichment_budget is not None and (args.enrichment_budget < 0 or not args.enrich_metadata):
        parser.error("--enrichment-budget requires --enrich-metadata and a nonnegative number")
    if args.action == "showcases":
        if args.enrich_metadata or args.folder or args.uid or args.allow_missing_media or args.public_books:
            parser.error("showcases accepts --output and an optional anonymous --har")
    elif args.action == "studio":
        if args.har or args.allow_missing_media:
            parser.error("For studio, use --folder or the current directory and choose partial media in the browser")
    elif not args.uid or args.folder is None or args.har:
        parser.error("prepare/build require --uid and --folder; --har belongs to showcases")
    try:
        return run(args)
    except (OSError, ValueError, subprocess.SubprocessError) as exc:
        parser.exit(1, f"Personal Android: {exc}\n")


if __name__ == "__main__":
    raise SystemExit(main())
