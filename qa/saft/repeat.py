#!/usr/bin/env python3
"""Run the Kotlin matrix on an attached emulator and verify each Allure test result."""

import argparse
import csv
import json
import os
from pathlib import Path
import re
import subprocess
import tarfile

PACKAGE = "org.vibeorg.yaps"
RUNNER = PACKAGE + ".e2e/" + PACKAGE + ".e2e.framework.E2eRunner"
CASE_FILE = Path(__file__).with_name("cases.tsv")


def report(message, severity="notice"):
    prefix = f"::{severity} title=Kotlin E2E::" if os.environ.get("GITHUB_ACTIONS") == "true" else ""
    print(prefix + message.replace("\r", " ").replace("\n", " "), flush=True)


def require(condition, message):
    if not condition:
        report(message, severity="error")
        raise SystemExit(1)


def record_crash_buffer(adb, output):
    try:
        crash = subprocess.run(
            adb + ["logcat", "-b", "crash", "-d", "-v", "brief", "-t", "100"],
            capture_output=True,
            text=True,
            timeout=15,
        )
    except subprocess.TimeoutExpired:
        report("ADB timed out while reading the device crash buffer.", severity="warning")
        return
    (output / "crash.txt").write_text(crash.stdout + crash.stderr)
    if crash.returncode != 0:
        report(f"ADB crash buffer unavailable: {crash.stderr.strip()[:400]}", severity="warning")
        return
    signatures = re.findall(r"^.*(?:Fatal signal|>>> |FATAL EXCEPTION|Process: |Error: ).*$", crash.stdout, re.MULTILINE)
    if signatures:
        report("Android crash buffer: " + " | ".join(signatures[-6:])[:650], severity="warning")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--runs", type=int, default=3)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=False)
    prefix = [args.adb] + (["-s", args.serial] if args.serial else [])
    with CASE_FILE.open() as handle:
        expected = {int(case["id"]): case["title"] for case in csv.DictReader(handle, delimiter="\t")}
    reports = []
    for index in range(1, args.runs + 1):
        output = args.output / f"run-{index}"
        output.mkdir()
        subprocess.run(prefix + ["shell", "run-as", PACKAGE, "rm", "-rf", "files/allure-results"], check=True)
        transcript = output / "instrumentation.txt"
        try:
            with transcript.open("w", encoding="utf-8") as log:
                run = subprocess.run(
                    prefix + ["shell", "am", "instrument", "-w", "-r", "-e", "qa_trace", "true", RUNNER],
                    stdout=log,
                    stderr=subprocess.STDOUT,
                    timeout=900,
                )
        except subprocess.TimeoutExpired:
            record_crash_buffer(prefix, output)
            require(False, f"Run {index}: instrumentation exceeded 900 seconds. See {transcript.name}.")
        stdout = transcript.read_text(encoding="utf-8", errors="replace")
        completed = run.returncode == 0 and "INSTRUMENTATION_CODE: -1" in stdout
        if not completed:
            record_crash_buffer(prefix, output)
        trailer = " | ".join(line for line in stdout.splitlines()[-8:] if line)[:650]
        require(
            completed,
            f"Run {index}: runner did not complete (adb exit {run.returncode}). {trailer}",
        )
        with (output / "allure.tar").open("wb") as target:
            subprocess.run(
                prefix + ["exec-out", "run-as", PACKAGE, "tar", "-c", "-C", "files", "allure-results"],
                stdout=target,
                check=True,
                timeout=60,
            )
        measurements = {}
        with tarfile.open(output / "allure.tar") as archive:
            for file in archive.getmembers():
                if not file.isfile() or not file.name.endswith("-result.json"):
                    continue
                result = json.load(archive.extractfile(file))
                case_id = int(re.fullmatch(r"Локальный тест-кейс (\d+)", result["description"])[1])
                require(case_id not in measurements, f"Run {index}: repeated case {case_id}")
                milliseconds = result["stop"] - result["start"]
                measured = {
                    "title": result["name"],
                    "status": result["status"],
                    "ms": milliseconds,
                    "steps": len(result.get("steps", [])),
                    "message": ((result.get("statusDetails") or {}).get("message") or "")[:300],
                }
                measurements[case_id] = measured
        reports.append(measurements)
        (args.output / "summary.json").write_text(json.dumps(reports, ensure_ascii=False, indent=2))
        text = f"OK ({len(expected)} tests)"
        require(measurements.keys() == expected.keys(), f"Run {index}: unexpected case IDs {sorted(measurements)}")
        for case_id, row in measurements.items():
            require(row["title"] == expected[case_id], f"Run {index}: wrong title on case {case_id}")
            require(
                row["status"] == "passed" and row["steps"] >= 2,
                f"Run {index}: case {case_id} = {row['status']}, {row['steps']} steps. {row['message']}",
            )
            require(0 < row["ms"] <= 120_000, f"Run {index}: case {case_id} took {row['ms']} ms")
        require(text in stdout, f"Run {index}: JUnit did not confirm {len(expected)} passed tests")
        report(f"Run {index}: {len(measurements)} cases passed, longest {max(r['ms'] for r in measurements.values())} ms")


if __name__ == "__main__":
    main()
