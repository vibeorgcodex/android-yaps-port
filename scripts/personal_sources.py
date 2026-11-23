"""Run collectors explicitly installed by the operator on the preparation computer."""
from contextlib import contextmanager
import json
import os
from pathlib import Path
import subprocess
import tempfile

SERVICES = {"kinopoisk", "bookmate", "music"}


def collector_config():
    location = os.environ.get("YAPS_COLLECTOR_CONFIG")
    if not location:
        return {}
    values = json.loads(Path(location).expanduser().read_text(encoding="utf-8-sig"))
    sources = values.get("sources") if isinstance(values, dict) else None
    if not isinstance(values, dict) or values.get("schemaVersion") != 1 or not isinstance(sources, dict) or not set(sources) <= SERVICES:
        raise ValueError("Invalid YAPS_COLLECTOR_CONFIG")
    for service, cfg in sources.items():
        if not isinstance(cfg, dict) or set(cfg) != {"argv", "entry"}:
            raise ValueError(f"{service}: expected argv and entry")
        argv = cfg["argv"]
        if not isinstance(argv, list) or not argv or not all(isinstance(v, str) and v for v in argv):
            raise ValueError(f"{service}: invalid collector arguments")
        if not Path(argv[0]).is_absolute() or not os.access(argv[0], os.X_OK):
            raise ValueError(f"{service}: configure an installed executable by its absolute path")
        entry = Path(cfg["entry"])
        if not entry.parts or entry.is_absolute() or ".." in entry.parts or "\\" in str(entry):
            raise ValueError(f"{service}: collector entry must be inside its output")
    return sources


@contextmanager
def source_locations(uid, supplied, output):
    """Use handed-in exports first; run independent missing sources into a fresh workspace."""
    sources = {}
    for name in sorted(SERVICES):
        location = supplied.get(name) or os.environ.get("YAPS_" + name.upper() + "_EXPORT")
        if location:
            sources[name] = str(location).replace("{uid}", uid)
    config = collector_config()
    pending = [name for name in config if name not in sources]
    if not pending:
        yield sources
        return
    output.mkdir(parents=True, mode=0o700, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".viewer-capture-", dir=output) as tmp:
        for name in pending:
            cfg = config[name]
            dest = Path(tmp) / name
            dest.mkdir(mode=0o700)
            argv = [token.replace("{uid}", uid).replace("{output}", str(dest)) for token in cfg["argv"]]
            # Only operator configuration supplies executable and arguments. Uploaded files
            # never select a command. Browser state and the collector's stderr stay local.
            log = dest / ".collector.log"
            with log.open("wb") as stream:
                result = subprocess.run(argv, stdin=subprocess.DEVNULL, stdout=stream, stderr=subprocess.STDOUT, cwd=dest)
            if result.returncode:
                raise ValueError(f"{name}: the configured collector exited with status {result.returncode}")
            entry = (dest / cfg["entry"].replace("{uid}", uid)).resolve()
            if not entry.is_relative_to(dest) or not entry.is_file() or entry == log:
                raise ValueError(f"{name}: collector did not produce its configured export")
            sources[name] = str(entry)
        yield sources
