import contextlib
import csv
import io
import json
import shutil
import sys
import tempfile
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from unittest.mock import patch
from urllib.error import HTTPError

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import import_payout as adapter


class PayoutTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.queue = self.root / "queue"
        self.seal = self.queue / "po_Example"
        shutil.copytree(adapter.EXAMPLE, self.seal)
        self.inbox = self.root / "inbox"

    def publish(self, change=lambda reply: None):
        def get(path, params):
            reply = adapter.example_api(path, params)
            change(reply)
            return reply
        return adapter.publish(self.seal, self.inbox, get)

    def test_net_amount_and_refund_are_signed_and_pagination_is_complete(self):
        dest = self.publish()
        with (dest / "bank.csv").open() as bank:
            rows = list(csv.DictReader(bank))
        self.assertEqual([(r["external_transaction_id"], r["net_minor"], r["fee_minor"]) for r in rows],
                         [("ch_Example", "9700", "300"), ("re_Example", "-2000", "0")])
        self.assertEqual(sum(int(r["net_minor"]) for r in rows), 7700)

    def test_concurrent_replay_and_immutable_conflict(self):
        with ThreadPoolExecutor(2) as workers:
            paths = list(workers.map(lambda _: self.publish(), range(2)))
        self.assertEqual(paths[0], paths[1])
        self.assertEqual(list(self.inbox.iterdir()), [paths[0]])
        def changed_source(reply):
            if reply.get("has_more"):
                reply["data"][0]["source"] = "ch_Different"
        with self.assertRaisesRegex(ValueError, "immutable"):
            self.publish(changed_source)
        self.assertNotIn("Different", (paths[0] / "bank.csv").read_text())

    def test_rejects_invalid_payouts_without_publishing(self):
        for field, bad in [("livemode", True), ("automatic", False), ("status", "failed"),
                           ("reconciliation_status", "in_progress"), ("amount", 7800), ("reversed_by", "po_X")]:
            with self.subTest(field=field), self.assertRaises(ValueError):
                self.publish(lambda r: r.update({field: bad}) if r["object"] == "payout" else None)
            self.assertFalse(self.inbox.exists())

    def test_interrupted_or_repeated_page_does_not_publish(self):
        def fail_page2(path, params):
            if params.get("starting_after"):
                raise TimeoutError()
            return adapter.example_api(path, params)
        with self.assertRaises(TimeoutError):
            adapter.publish(self.seal, self.inbox, fail_page2)
        def repeat(reply):
            if reply.get("has_more") is False:
                reply["data"][0]["id"] = "txn_Charge"
        with self.assertRaisesRegex(ValueError, "duplicate"):
            self.publish(repeat)
        self.assertFalse(self.inbox.exists())

    def test_checks_amount_identity_currency_window_and_supported_types(self):
        for change in [{"net": 1}, {"type": "adjustment"}, {"currency": "eur"}, {"available_on": 2000000000}]:
            with self.subTest(change=change), self.assertRaises(ValueError):
                self.publish(lambda r: r["data"][0].update(change) if r.get("has_more") else None)
            self.assertFalse(self.inbox.exists())

    def test_payout_offset_and_standalone_fee(self):
        def more(reply):
            if reply["object"] == "payout":
                reply["amount"] -= 10
            if reply.get("has_more") is False:
                base = reply["data"][0]
                reply["data"].extend([dict(base, id="txn_Fee", type="stripe_fee", source=None, net=-10, amount=-10),
                                      dict(base, id="txn_Payout", type="payout", source="po_Example", net=-7690, amount=-7690)])
        dest = self.publish(more)
        bank = (dest / "bank.csv").read_text()
        self.assertIn("txn_Fee", bank)
        self.assertNotIn("txn_Payout", bank)

    def test_independent_ledger_tampering_rejected_before_api(self):
        with (self.seal / "platform.csv").open("a") as f:
            f.write("tampered")
        with self.assertRaisesRegex(ValueError, "checksum"):
            adapter.publish(self.seal, self.inbox, lambda *args: self.fail("unexpected API call"))

    def test_sync_skips_completed_payout_and_rejects_changed_seal(self):
        with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(adapter.sync(self.queue, self.inbox, adapter.example_api), 0)
            no_call = lambda *args: self.fail("unexpected second API call")
            self.assertEqual(adapter.sync(self.queue, self.inbox, no_call), 0)
            req = self.seal / "request.json"
            body = json.loads(req.read_text())
            body["asOf"] = "2026-01-14T00:00:00Z"
            req.write_text(json.dumps(body))
            self.assertEqual(adapter.sync(self.queue, self.inbox, no_call), 1)

    def test_rate_limit_stops_queue(self):
        other = self.queue / "po_Z"
        shutil.copytree(self.seal, other)
        path = other / "request.json"
        path.write_text(path.read_text().replace("po_Example", "po_Z"))
        requests = []
        def limited(path, params):
            requests.append(path)
            raise HTTPError("https://api.stripe.com", 429, "limited", {}, None)
        with contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(adapter.sync(self.queue, self.inbox, limited), 1)
        self.assertEqual(requests, ["payouts/po_Example"])

    def test_https_request_uses_test_key_fixed_origin_and_cursor(self):
        for bad in [None, "sk_live_Example", "pk_test_Example"]:
            with self.assertRaises(ValueError):
                adapter.stripe_api(bad)
        with patch.object(adapter, "build_opener") as build:
            client = adapter.stripe_api("rk_test_Example")
            build.return_value.open.return_value = io.BytesIO(b'{"object":"list"}')
            self.assertEqual(client("balance_transactions", {"payout": "po_Example", "starting_after": "txn_1"}), {"object": "list"})
            request = build.return_value.open.call_args.args[0]
            self.assertEqual(request.full_url, "https://api.stripe.com/v1/balance_transactions?payout=po_Example&starting_after=txn_1")
            self.assertEqual(request.get_header("Authorization"), "Bearer rk_test_Example")
            self.assertIsInstance(build.call_args.args[0], adapter.NoRedirect)


if __name__ == "__main__":
    unittest.main()
