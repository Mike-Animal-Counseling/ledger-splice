#!/usr/bin/env python3
"""Build an atomic synthetic delivery with independently specified per-key outcomes."""
import argparse
import csv
from collections import defaultdict
import hashlib
import json
import os
from pathlib import Path
import random
import re
import tempfile

parser = argparse.ArgumentParser()
parser.add_argument("destination", type=Path, help="a new dataset directory; its basename is the dataset ID")
parser.add_argument("--keys", type=int, default=1000)
parser.add_argument("--seed", type=int, default=1)
args = parser.parse_args()
target = args.destination.resolve()
if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{0,99}", target.name) or not 1 <= args.keys <= 16000:
    parser.error("invalid dataset ID or key count")
if target.exists():
    parser.error("destination exists")
root = Path(__file__).resolve().parents[1]
fixture = root / "src/main/resources/demo-v1"
rng = random.Random(args.seed)

def groups(file):
    result = defaultdict(list)
    with file.open(encoding="utf-8", newline="") as stream:
        reader = csv.DictReader(stream)
        for row in reader:
            result[row["external_transaction_id"]].append(row)
        return reader.fieldnames, result

sources = {name: groups(fixture / (name + ".csv")) for name in ("platform","bank")}
sources["expected"] = groups(root / "src/test/resources/expected.csv")
manifest = json.loads((fixture / "manifest.json").read_text())
manifest["datasetId"] = target.name
target.parent.mkdir(parents=True, exist_ok=True)
with tempfile.TemporaryDirectory(dir=target.parent, prefix=".generate-") as scratch:
    staging = Path(scratch) / target.name
    staging.mkdir()
    chosen = [(rng.randrange(1,13), rng.randrange(0,100000)) for _ in range(args.keys)]
    for name,(fields,templates) in sources.items():
        file = staging / (name + ".csv")
        count = 0
        with file.open("w",encoding="utf-8",newline="") as stream:
            writer = csv.DictWriter(stream,fieldnames=fields,lineterminator="\n")
            writer.writeheader()
            for i,(case,offset) in enumerate(chosen):
                pattern = f"T{case:02}"
                key = f"TX{i:06}"
                for template in templates[pattern]:
                    row = dict(template)
                    row["external_transaction_id"] = key
                    for field in ("source_event_id","settlement_ref"):
                        if field in row:
                            row[field] = row[field].replace(pattern,key)
                    for field in ("gross_minor","net_minor"):
                        if row.get(field):
                            row[field] = str(int(row[field]) + offset)
                    if name == "expected":
                        row["explanation"] = f"Golden case {pattern}"
                    writer.writerow(row)
                    count += 1
        if name in manifest["sources"]:
            if count > 20000:
                parser.error("raw row limit exceeded")
            manifest["sources"][name].update(rawRows=count, sha256=hashlib.sha256(file.read_bytes()).hexdigest())
        file.chmod(0o644)
    (staging / "manifest.json").write_text(json.dumps(manifest,indent=2) + "\n")
    (staging / "manifest.json").chmod(0o644)
    staging.chmod(0o755)
    os.rename(staging,target)
print(f"{target.name}: {args.keys} keys; seed={args.seed}")
