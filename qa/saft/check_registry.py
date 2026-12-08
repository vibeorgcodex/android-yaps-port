#!/usr/bin/env python3
"""Check that the E2E registry and Kotlin test annotations describe the same cases."""

import csv
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[2]
E2E = ROOT / "app/src/androidTest/kotlin/org/vibeorg/yaps/e2e"


def main():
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


if __name__ == "__main__":
    main()
