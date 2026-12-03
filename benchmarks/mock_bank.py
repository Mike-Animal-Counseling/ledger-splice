#!/usr/bin/env python3
"""A local, synthetic bank statement endpoint for repeatable integration and I/O studies."""
import argparse
import collections
import hashlib
import re
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument("--port", type=int, default=18088)
parser.add_argument("--delay-ms", type=int, default=50)
parser.add_argument("--jitter-ms", type=int, default=0)
parser.add_argument("--seed", type=int, default=1)
parser.add_argument("--fail-first", type=int, default=0)
parser.add_argument("--status", type=int, choices=[429, 500, 503], default=503)
parser.add_argument("--retry-after", type=int, default=1)
parser.add_argument("--max-active", type=int, default=16)
args = parser.parse_args()
if min(args.delay_ms, args.jitter_ms, args.fail_first, args.retry_after) < 0 or args.max_active < 1:
    parser.error("invalid scenario limits")
payload = (Path(__file__).resolve().parents[1] / "src/main/resources/demo-v1/bank.csv").read_bytes()
slots = threading.BoundedSemaphore(args.max_active)
attempts = collections.Counter()
lock = threading.Lock()

class Statement(BaseHTTPRequestHandler):
    def do_GET(self):
        if not re.fullmatch(r"/statements/[A-Za-z0-9][A-Za-z0-9_.-]{0,99}/bank\.csv", self.path):
            self.send_error(404)
            return
        if not slots.acquire(blocking=False):
            self.fault(429)
            return
        try:
            attempt = 1
            if args.fail_first:
                with lock:
                    attempts[self.path] += 1
                    attempt = attempts[self.path]
            stable = hashlib.sha256(f"{args.seed}:{self.path}:{attempt}".encode()).digest()
            jitter = int.from_bytes(stable[:4], "big") % (args.jitter_ms + 1)
            time.sleep((args.delay_ms + jitter) / 1000)
            if attempt <= args.fail_first:
                self.fault(args.status)
                return
            self.send_response(200)
            self.send_header("Content-Type", "text/csv")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)
        except (BrokenPipeError, ConnectionResetError):
            pass
        finally:
            slots.release()

    def fault(self, status):
        self.send_response(status)
        self.send_header("Retry-After", str(args.retry_after))
        self.send_header("Content-Length", "0")
        self.end_headers()

    def log_message(self, *args):
        pass

ThreadingHTTPServer(("127.0.0.1", args.port), Statement).serve_forever()
