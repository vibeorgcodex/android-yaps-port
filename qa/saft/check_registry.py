#!/usr/bin/env python3
"""Check that the E2E registry and Kotlin test annotations describe the same cases."""

import argparse
import csv
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[2]
E2E = ROOT / "app/src/androidTest/kotlin/org/vibeorg/yaps/e2e"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--require-kotlin-app", action="store_true", help="Require all handwritten app sources to be Kotlin")
    args = parser.parse_args()
    actual = []
    annotation = re.compile(r'@Test\s+@EndToEnd\(id = (\d+), title = "([^"]+)"\)\s+fun (\w+)')
    for scenario in sorted((E2E / "scenario").glob("*.kt")):
        source = scenario.read_text()
        cases = annotation.findall(source)
        assert len(cases) == source.count("@Test"), scenario.name
        assert source.count(" : BaseScenario()") == 1, scenario.name
        assert len(cases) == len(re.findall(r"\bscenario(?:\(| \{)", source)), scenario.name
        actual.extend((case_id, scenario.stem, method, title) for case_id, title, method in cases)
    with Path(__file__).with_name("cases.tsv").open() as handle:
        expected = list(csv.reader(handle, delimiter="\t"))[1:]
    assert sorted(actual) == sorted(map(tuple, expected))
    assert len({row[0] for row in actual}) == len(actual)
    assert len(actual) >= 6
    kotlin = "\n".join(path.read_text() for path in E2E.rglob("*.kt"))
    assert not re.search(r"\b(?:Thread|SystemClock)\.sleep\(", kotlin)
    assert not re.search(r"onView\(withText\(|By\.text\(", kotlin)
    screens = list((E2E / "screen").glob("*Screen.kt"))
    elements = list((E2E / "screen/element").glob("*.kt"))
    assert len(screens) - 1 >= 4
    assert len(elements) >= 2
    print(f"{len(actual)} E2E cases with unique IDs, {len(screens) - 1} Screen Objects, {len(elements)} Element Objects, 0 sleeps and 0 text selectors")
    app_root = ROOT / "app/src/main"
    kotlin_sources = list(app_root.rglob("*.kt"))
    java_sources = sorted(app_root.rglob("*.java"))
    total_sources = len(kotlin_sources) + len(java_sources)
    assert total_sources > 0
    share = 100 * len(kotlin_sources) / total_sources
    print(f"Application sources: {len(kotlin_sources)} Kotlin, {len(java_sources)} Java, {share:.1f}% Kotlin")
    if args.require_kotlin_app and java_sources:
        for path in java_sources:
            print(path.relative_to(ROOT))
        raise SystemExit("Application source migration is incomplete")


if __name__ == "__main__":
    main()
