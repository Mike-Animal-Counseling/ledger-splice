#!/usr/bin/env python3
"""Compare all result keys, amounts and flags against an independent golden CSV."""
import argparse
import csv
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument("expected", type=Path)
parser.add_argument("report", type=Path)
args = parser.parse_args()

def load(file, golden):
    results = {}
    with file.open(encoding="utf-8", newline="") as source:
        for row in csv.DictReader(source):
            key = row["external_transaction_id" if golden else "transaction_id"]
            if key in results:
                raise SystemExit(f"Duplicate business key {key} in {file}")
            results[key] = (row["primary_result" if golden else "classification"], row["difference_minor"],
                            row["flag"] == "LATE_SETTLEMENT" if golden else row["late"].lower() == "true")
    return results

expected, actual = load(args.expected, True), load(args.report, False)
errors = [key for key in expected.keys() | actual.keys() if expected.get(key) != actual.get(key)]
if errors:
    raise SystemExit(f"{len(errors)} mismatches; first keys: {sorted(errors)[:5]}")
print(f"Verified {len(actual)} unique transaction results, differences and late flags.")
