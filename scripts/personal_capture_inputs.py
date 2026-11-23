"""Prepare locally saved viewer captures for the builder and the operator studio."""
import json
from pathlib import Path
import subprocess
import tempfile

RAW_NAMES = {
    "kinopoisk": {"--kinopoisk": "kinopoisk.har"},
    "bookmate": {"--bookmate": "bookmate.har", "--books-json": "books.json", "--audiobooks-json": "audiobooks.json"},
}
NORMALIZED = {"kinopoisk": ("kinopoisk.json", "kinopoisk/export.json", "OTT.html", "kinopoisk/OTT.html"),
              "bookmate": ("bookmate.json", "bookmate/export.json")}
INCOMPLETE = ("missingOrPrivateAssetReferences", "unusableAssetReferences", "conflictingCapturedAssets",
              "missingResponseBodies", "unrecognizedResponses", "unsuccessfulResponses", "filesWithoutRecognizedViewerRoutes")


def resolve_captures(repo, interpreter, source, work, output, uid, allow_missing):
    """Convert named raw captures locally before passing only provider outputs to the builder."""
    if not source.is_dir():
        return [], None
    choices = {}
    for service, options in RAW_NAMES.items():
        chosen = {}
        for flag, name in options.items():
            matches = [p for p in (source / name, source / service / name) if p.exists() or p.is_symlink()]
            if len(matches) > 1:
                raise ValueError(f"Multiple {name} inputs. Keep one copy in the source folder.")
            if matches:
                file = matches[0]
                if not file.resolve(strict=True).is_relative_to(source) or not file.is_file():
                    raise ValueError(f"Raw {service} inputs must be files within the supplied folder")
                chosen[flag] = file
        if not chosen:
            continue
        if any((source / name).is_file() for name in NORMALIZED[service]):
            raise ValueError(f"Both a raw capture and a ready {service} export are present. Choose one.")
        if "--bookmate" in chosen and len(chosen) > 1:
            raise ValueError("Choose the Bookmate HAR or the saved JSON responses, rather than both")
        choices[service] = chosen
    if not choices:
        return [], None
    owner = work / "capture-owner.json"
    owner.write_text(json.dumps({"ownerUid": uid}), encoding="utf-8")
    owner.chmod(0o600)
    dest = work / "prepared-captures"
    cmd = [interpreter, repo / "scripts/import-viewer-session.py", "--owner", owner, "--output", dest]
    for selected in choices.values():
        for flag, file in selected.items():
            cmd.extend([flag, file])
    saved = subprocess.run(cmd, cwd=repo, capture_output=True, text=True)
    if saved.returncode:
        # The importer emits only a controlled diagnostic and counts; no raw records.
        raise ValueError(saved.stderr.strip() or "Could not identify this owner's viewer responses")
    report = json.loads((dest / "capture-report.json").read_text(encoding="utf-8"))
    report_file = output / "viewer-capture-report.json"
    with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=output, delete=False) as handle:
        json.dump(report, handle, ensure_ascii=False, indent=2)
        handle.write("\n")
        pending = Path(handle.name)
    pending.replace(report_file)
    counts = report["counts"]
    if (report["servicesWithoutAcceptedResponses"] or any(counts.get(key, 0) for key in INCOMPLETE)) and not allow_missing:
        raise ValueError("The capture is incomplete. See viewer-capture-report.json. Capture the missing responses "
                         "or explicitly choose --allow-missing-media for a partial result.")
    overrides = []
    for service in choices:
        file = dest / (service + ".json")
        if file.is_file():
            overrides.extend(["--" + service, file])
    return overrides, report
