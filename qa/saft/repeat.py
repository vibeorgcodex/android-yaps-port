#!/usr/bin/env python3
"""Run the Kotlin matrix on an attached emulator and verify each Allure test result."""

import argparse
import csv
import json
from pathlib import Path
import re
import subprocess
import tarfile

PACKAGE = "org.vibeorg.yaps"
RUNNER = PACKAGE + ".e2e/" + PACKAGE + ".e2e.framework.E2eRunner"
CASE_FILE = Path(__file__).with_name("cases.tsv")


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
        run = subprocess.run(
            prefix + ["shell", "am", "instrument", "-w", "-r", RUNNER],
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            timeout=900,
        )
        (output / "instrumentation.txt").write_text(run.stdout)
        assert run.returncode == 0 and "INSTRUMENTATION_CODE: -1" in run.stdout, output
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
                assert case_id not in measurements, f"Repeated case {case_id}"
                milliseconds = result["stop"] - result["start"]
                measured = {
                    "title": result["name"],
                    "status": result["status"],
                    "ms": milliseconds,
                    "steps": len(result.get("steps", [])),
                }
                measurements[case_id] = measured
        reports.append(measurements)
        (args.output / "summary.json").write_text(json.dumps(reports, ensure_ascii=False, indent=2))
        text = f"OK ({len(expected)} tests)"
        assert run.returncode == 0 and text in run.stdout, output
        assert measurements.keys() == expected.keys(), output
        for case_id, row in measurements.items():
            assert row["title"] == expected[case_id], row
            assert row["status"] == "passed" and row["steps"] >= 2, row
            assert 0 < row["ms"] <= 120_000, row
        print(f"Run {index}: {len(measurements)} cases passed, longest {max(r['ms'] for r in measurements.values())} ms", flush=True)


if __name__ == "__main__":
    main()
