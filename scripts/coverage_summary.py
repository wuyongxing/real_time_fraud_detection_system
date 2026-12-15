#!/usr/bin/env python3
"""Print a Markdown coverage summary from JaCoCo CSV reports."""

from __future__ import annotations

import csv
from pathlib import Path


MODULES = [
    ("fraud-domain", Path("fraud-domain/target/site/jacoco/jacoco.csv")),
    ("fraud-service", Path("fraud-service/target/site/jacoco/jacoco.csv")),
]


def main() -> None:
    print("| Module | Line coverage | Branch coverage | Instruction coverage | Methods |")
    print("|---|---:|---:|---:|---:|")
    total = {
        "LINE_MISSED": 0,
        "LINE_COVERED": 0,
        "BRANCH_MISSED": 0,
        "BRANCH_COVERED": 0,
        "INSTRUCTION_MISSED": 0,
        "INSTRUCTION_COVERED": 0,
        "METHOD_MISSED": 0,
        "METHOD_COVERED": 0,
    }
    for module, csv_path in MODULES:
        if not csv_path.is_file():
            print(f"| {module} | report not generated | - | - | - |")
            continue
        values = {key: 0 for key in total}
        with csv_path.open(encoding="utf-8", newline="") as handle:
            for row in csv.DictReader(handle):
                for key in values:
                    values[key] += int(row[key])
            for key in total:
                total[key] += values[key]
        print(
            f"| {module} | {percent(values, 'LINE')} | {percent(values, 'BRANCH')} "
            f"| {percent(values, 'INSTRUCTION')} | {percent(values, 'METHOD')} |"
        )
    print(
        f"| **Total** | **{percent(total, 'LINE')}** | **{percent(total, 'BRANCH')}** "
        f"| **{percent(total, 'INSTRUCTION')}** | **{percent(total, 'METHOD')}** |"
    )


def percent(values: dict[str, int], kind: str) -> str:
    covered = values[f"{kind}_COVERED"]
    missed = values[f"{kind}_MISSED"]
    total = covered + missed
    if total == 0:
        return "n/a"
    return f"{covered}/{total} ({covered / total * 100:.1f}%)"


if __name__ == "__main__":
    main()
