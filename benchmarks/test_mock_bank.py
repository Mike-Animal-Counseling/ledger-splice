"""Integration check for fault scenarios exposed by the standalone local mock."""
import http.client
import socket
import subprocess
import sys
import time
import unittest
from pathlib import Path


class MockBankTest(unittest.TestCase):
    def start(self, *options):
        with socket.socket() as listener:
            listener.bind(("127.0.0.1", 0))
            port = listener.getsockname()[1]
        cmd = [sys.executable, str(Path(__file__).with_name("mock_bank.py")), "--port", str(port), "--delay-ms", "0", *options]
        server = subprocess.Popen(cmd)
        self.addCleanup(server.wait, 5)
        self.addCleanup(server.terminate)
        for _ in range(100):
            if server.poll() is not None:
                self.fail("mock failed to bind")
            try:
                with socket.create_connection(("127.0.0.1", port), timeout=.1):
                    return port
            except OSError:
                time.sleep(.02)
        self.fail("mock did not start")

    def fetch(self, port):
        c = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
        try:
            c.request("GET", "/statements/demo-v1/bank.csv")
            r = c.getresponse()
            return r.status, r.getheader("Retry-After"), r.read()
        finally:
            c.close()

    def test_reset_mid_body_then_recovers(self):
        port = self.start("--reset-first", "1")
        with self.assertRaises((http.client.IncompleteRead, ConnectionResetError, http.client.RemoteDisconnected)):
            self.fetch(port)
        self.assertEqual(self.fetch(port)[0], 200)

    def test_rolling_rate_budget_and_recovery(self):
        port = self.start("--max-rps", "1")
        self.assertEqual(self.fetch(port)[0], 200)
        self.assertEqual(self.fetch(port)[:2], (429, "1"))
        time.sleep(1.05)
        self.assertEqual(self.fetch(port)[0], 200)


if __name__ == "__main__":
    unittest.main()
