#!/usr/bin/env python3
"""Create a private custom-format dump or restore a dump into a fresh scratch database."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile
import uuid

parser = argparse.ArgumentParser()
parser.add_argument("operation", choices=["create", "verify"])
parser.add_argument("file", type=Path)
parser.add_argument("--mode", choices=["demo", "daily"], default="daily")
args = parser.parse_args()
archive = args.file.resolve()
root = Path(__file__).resolve().parents[1]
prefix = ["docker", "compose", "--env-file", str(root / ".local" / (args.mode + ".env")),
          "-p", "ledgersplice-" + args.mode, "exec", "-T", "db"]

def db(*argv, **kwargs):
    return subprocess.run(prefix + list(argv), check=True, cwd=root, **kwargs)

if args.operation == "create":
    with tempfile.NamedTemporaryFile(dir=archive.parent, prefix=".ledger-dump-") as temp:
        db("pg_dump", "-U", "postgres", "-Fc", "ledger", stdout=temp)
        temp.flush()
        os.fsync(temp.fileno())
        temp.seek(0)
        db("pg_restore", "--list", stdin=temp, stdout=subprocess.DEVNULL)
        os.link(temp.name, archive)
    print(f"Backup saved to {archive}")
else:
    scratch = "ledger_drill_" + uuid.uuid4().hex
    with archive.open("rb") as stream:
        db("createdb", "-U", "postgres", scratch)
        try:
            db("pg_restore", "-U", "postgres", "--exit-on-error", "--single-transaction", "-d", scratch, stdin=stream)
            result = db("psql", "-XAt", "-v", "ON_ERROR_STOP=1", "-U", "postgres", "-d", scratch, "-c", """
                SELECT count(*) FROM reconciliation_run r WHERE item_count <> (
                  SELECT count(*) FROM reconciliation_item i WHERE i.run_id=r.id)
                  OR manifest_hash <> encode(sha256(manifest),'hex')
                  OR (convert_from(manifest,'UTF8')::jsonb #>> '{sources,bank,sha256}') IS DISTINCT FROM encode(sha256(bank_csv),'hex')
                  OR (convert_from(manifest,'UTF8')::jsonb #>> '{sources,platform,sha256}') IS DISTINCT FROM encode(sha256(platform_csv),'hex')
                """, text=True, capture_output=True)
            if result.stdout.strip() != "0":
                raise SystemExit("Restored snapshot failed ledger integrity checks")
            db("psql","-XAt","-U","postgres","-d",scratch,"-c",
               "SELECT count(*) AS runs, coalesce(sum(item_count),0) AS items FROM reconciliation_run")
            print("Verified run counts, source checksums and manifest hashes in the restored database.")
        finally:
            db("dropdb", "-U", "postgres", scratch)
