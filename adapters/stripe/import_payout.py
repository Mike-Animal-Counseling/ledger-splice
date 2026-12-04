"""Publish one Stripe sandbox automatic payout and an independently sealed platform ledger."""
import argparse
import csv
import datetime as dt
import hashlib
import io
import json
import os
import re
import sys
import tempfile
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import HTTPRedirectHandler, Request, build_opener

EXAMPLE = Path(__file__).with_name("example")
LIMIT = 8 * 1024 * 1024
MAX_ROWS = 20_000
UNITS = {"usd": 2, "eur": 2, "gbp": 2, "cad": 2, "aud": 2, "jpy": 0}
COMMON = ["merchant_id", "business_date", "external_transaction_id", "source_event_id"]
PLATFORM = COMMON + ["source_version", "status", "gross_minor", "currency", "business_at", "available_at"]
BANK = COMMON + ["settlement_ref", "status", "net_minor", "fee_minor", "currency", "settled_at", "available_at"]


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def bounded(stream):
    data = stream.read(LIMIT + 1)
    require(len(data) <= LIMIT, "input exceeds 8 MiB")
    return data


def read(path):
    with path.open("rb") as f:
        return bounded(f)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def integer(value):
    require(type(value) is int and -(2**63) <= value < 2**63, "invalid integer field")
    return value


def instant(epoch):
    return dt.datetime.fromtimestamp(integer(epoch), dt.timezone.utc)


def utc(value):
    return value.isoformat().replace("+00:00", "Z")


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def stripe_api(key):
    require(isinstance(key, str) and re.fullmatch(r"(sk|rk)_test_[A-Za-z0-9]+", key),
            "configure STRIPE_TEST_KEY with a sandbox secret or restricted test key")
    opener = build_opener(NoRedirect())

    def get(path, params):
        url = "https://api.stripe.com/v1/" + path
        if params:
            url += "?" + urlencode(params)
        request = Request(url, headers={"Authorization": "Bearer " + key, "Stripe-Version": "2024-06-20"})
        with opener.open(request, timeout=15) as response:
            return json.loads(bounded(response))
    return get


def example_api(path, params):
    if path == "payouts/po_Example":
        return json.loads(read(EXAMPLE / "payout.json"))
    require(path == "balance_transactions" and params["payout"] == "po_Example", "unexpected example endpoint")
    cursor = params.get("starting_after")
    require(cursor in (None, "txn_Charge"), "unexpected example cursor")
    return json.loads(read(EXAMPLE / ("page2.json" if cursor else "page1.json")))


def load_platform(directory):
    seal = json.loads(read(directory / "request.json"))
    platform = read(directory / "platform.csv")
    require(re.fullmatch(r"po_[A-Za-z0-9]{1,80}", seal["payout"]), "invalid payout ID")
    require(re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{0,99}", seal["merchantId"]), "invalid merchant")
    require(digest(platform) == seal["platformSHA256"], "sealed platform checksum mismatch")
    cutoff = dt.datetime.fromisoformat(seal["asOf"].replace("Z", "+00:00"))
    require(cutoff.utcoffset() == dt.timedelta(0) and cutoff <= dt.datetime.now(dt.timezone.utc), "invalid UTC cutoff")
    dt.date.fromisoformat(seal["businessDate"])
    currencies = {}
    seen = {}
    with io.StringIO(platform.decode("utf-8"), newline="") as f:
        rows = csv.DictReader(f, strict=True)
        require(rows.fieldnames == PLATFORM, "invalid platform header")
        count = 0
        for row in rows:
            count += 1
            require(count <= MAX_ROWS and None not in row and None not in row.values(), "invalid platform row")
            require(row["merchant_id"] == seal["merchantId"] and row["business_date"] == seal["businessDate"],
                    "platform row outside declared payout scope")
            currency = row["currency"]
            require(currency == currency.upper() and currency.lower() in UNITS, "unsupported platform currency")
            currencies[currency] = UNITS[currency.lower()]
            require(row["status"] in ("CAPTURED", "DECLINED", "CANCELLED") and integer(int(row["source_version"])) > 0,
                    "invalid platform status or version")
            integer(int(row["gross_minor"]))
            for field in ("external_transaction_id", "source_event_id"):
                value = row[field]
                require(value.strip() and len(value) <= 160 and value.isprintable(), "invalid platform identifier")
            require(seen.setdefault(row["source_event_id"], row) == row, "conflicting platform event")
            business = dt.datetime.fromisoformat(row["business_at"].replace("Z", "+00:00"))
            available = dt.datetime.fromisoformat(row["available_at"].replace("Z", "+00:00"))
            require(business.tzinfo is not None and available.tzinfo is not None and business <= available <= cutoff,
                    "platform row outside sealed time window")
    require(count == integer(seal["platformRows"]), "sealed platform row count mismatch")
    return seal, platform, cutoff, currencies


def statement(get, seal, cutoff):
    pid = seal["payout"]
    payout = get("payouts/" + pid, {})
    require(payout["object"] == "payout" and payout["id"] == pid and payout["livemode"] is False,
            "expected requested sandbox payout")
    require(payout["automatic"] is True and payout["status"] == "paid" and payout["reconciliation_status"] == "completed"
            and not payout.get("reversed_by") and not payout.get("original_payout"),
            "payout must be paid, automatic, unreversed and reconciliation-complete")
    currency = payout["currency"]
    require(currency in UNITS, "unsupported payout currency")
    amount = integer(payout["amount"])
    arrival = instant(payout["arrival_date"])
    require(arrival.date().isoformat() == seal["businessDate"] and arrival <= cutoff and instant(payout["created"]) <= cutoff,
            "payout outside declared scope or cutoff")
    rows = []
    seen = set()
    total = 0
    params = {"payout": pid, "limit": 100}
    while True:
        page = get("balance_transactions", params)
        require(page["object"] == "list" and type(page["data"]) is list and type(page["has_more"]) is bool
                and len(page["data"]) <= 100, "invalid Stripe list")
        for tx in page["data"]:
            tid = tx["id"]
            require(re.fullmatch(r"txn_[A-Za-z0-9]{1,100}", tid) and tid not in seen, "duplicate or invalid balance transaction")
            seen.add(tid)
            require(len(seen) <= MAX_ROWS + 1 and tx["object"] == "balance_transaction"
                    and tx["currency"] == currency and tx["status"] == "available", "invalid balance transaction scope")
            gross, fee, net = (integer(tx[k]) for k in ("amount", "fee", "net"))
            require(net + fee == gross, "gross, net and fee disagree")
            if tid == payout["balance_transaction"]:
                require(tx["type"] == "payout" and tx["source"] == pid and fee == 0 and net == -amount,
                        "unexpected payout offset")
                continue
            kind = tx["type"]
            if kind == "stripe_fee":
                require(gross <= 0, "invalid standalone Stripe fee")
                key = tid
            else:
                require(kind in ("charge", "refund"), "unsupported balance transaction type: " + str(kind))
                key = tx["source"]
                prefix = "ch_" if kind == "charge" else "re_"
                require(re.fullmatch(prefix + r"[A-Za-z0-9]{1,100}", key) and
                        ((kind == "charge" and gross >= 0) or (kind == "refund" and gross <= 0)), "invalid charge or refund")
            when = instant(tx["available_on"])
            require(when <= cutoff and instant(tx["created"]) <= cutoff, "balance transaction after cutoff")
            rows.append([seal["merchantId"], seal["businessDate"], key, tid, tid, "SETTLED",
                         net, fee, currency.upper(), utc(when), utc(when)])
            total += net
        if not page["has_more"]:
            break
        require(page["data"], "empty Stripe page with more results")
        params["starting_after"] = page["data"][-1]["id"]
    require(len(rows) <= MAX_ROWS and total == amount, "sum of included net amounts does not match payout or row limit")
    buf = io.StringIO(newline="")
    writer = csv.writer(buf, lineterminator="\n")
    writer.writerow(BANK)
    writer.writerows(sorted(rows, key=lambda row: row[3]))
    data = buf.getvalue().encode()
    require(len(data) <= LIMIT, "normalized bank statement exceeds 8 MiB")
    return data, len(rows), currency


def publish(directory, inbox, get, example=False):
    seal, platform, cutoff, currencies = load_platform(directory)
    bank, count, currency = statement(get, seal, cutoff)
    dataset = ("stripe-example-" if example else "stripe-") + seal["payout"]
    currencies[currency.upper()] = UNITS[currency]
    manifest = dict(datasetId=dataset, schemaVersion=1, ruleVersion="stripe-sandbox-v1", synthetic=True,
                    scope=dict(merchantId=seal["merchantId"], businessDate=seal["businessDate"], timezone="UTC"),
                    asOf=utc(cutoff), calendarVersion="utc-24h-v1", currencyMinorUnits=currencies,
                    sources={})
    files = {"platform.csv": platform, "bank.csv": bank}
    for side, size in [("platform", seal["platformRows"]), ("bank", count)]:
        name = side + ".csv"
        manifest["sources"][side] = dict(file=name, rawRows=size, sha256=digest(files[name]), complete=True,
                                         coverageUntil=utc(cutoff), partsExpected=1, partsReceived=1)
    files["manifest.json"] = (json.dumps(manifest, indent=2) + "\n").encode()
    inbox.mkdir(exist_ok=True, parents=True)
    dest = inbox / dataset
    with tempfile.TemporaryDirectory(prefix=".stripe-", dir=inbox) as tmp:
        stage = Path(tmp) / "batch"
        stage.mkdir(mode=0o755)
        for name, data in files.items():
            (stage / name).write_bytes(data)
            (stage / name).chmod(0o644)
        stage.chmod(0o755)
        try:
            stage.rename(dest)
        except OSError:
            if not dest.is_dir():
                raise
            require(all(read(dest / name) == content for name, content in files.items()),
                    "existing immutable payout differs from the proposed import")
    return dest


def sync(queue, inbox, get):
    failed = False
    for directory in sorted(queue.iterdir()):
        if not directory.is_dir() or not re.fullmatch(r"po_[A-Za-z0-9]{1,80}", directory.name):
            continue
        try:
            seal, platform, cutoff, _ = load_platform(directory)
            require(directory.name == seal["payout"], "queue name differs from payout ID")
            destination = inbox / ("stripe-" + directory.name)
            if destination.exists():
                manifest = json.loads(read(destination / "manifest.json"))
                require(manifest["datasetId"] == destination.name and manifest["ruleVersion"] == "stripe-sandbox-v1"
                        and manifest["asOf"] == utc(cutoff) and manifest["scope"]["merchantId"] == seal["merchantId"]
                        and manifest["scope"]["businessDate"] == seal["businessDate"]
                        and read(destination / "platform.csv") == platform
                        and digest(read(destination / "bank.csv")) == manifest["sources"]["bank"]["sha256"],
                        "published payout differs from queued seal")
                continue
            print(publish(directory, inbox, get))
        except HTTPError as error:
            print(f"{directory.name}: Stripe HTTP {error.code}", file=sys.stderr)
            failed = True
            if error.code in (401, 403, 429):
                break
        except (ValueError, KeyError, TypeError, OSError, OverflowError, csv.Error) as error:
            print(f"{directory.name}: {error}", file=sys.stderr)
            failed = True
    return int(failed)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["example", "import", "sync"])
    parser.add_argument("directory", nargs="?", type=Path, help="sealed platform directory for import, or parent queue for sync")
    parser.add_argument("--inbox", type=Path, default=Path("inbox"))
    args = parser.parse_args()
    example = args.mode == "example"
    if example != (args.directory is None):
        parser.error("import and sync need a directory; example uses the bundled input")
    try:
        get = example_api if example else stripe_api(os.environ.get("STRIPE_TEST_KEY"))
        if args.mode == "sync":
            return sync(args.directory, args.inbox, get)
        print(publish(EXAMPLE if example else args.directory, args.inbox, get, example))
    except (ValueError, KeyError, TypeError, OSError, OverflowError, csv.Error) as error:
        parser.exit(1, f"Stripe import: {error}\n")


if __name__ == "__main__":
    sys.exit(main())
