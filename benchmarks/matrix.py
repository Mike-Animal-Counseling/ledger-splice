"""Run equal-size I/O workloads sequentially on two JDKs with a local synthetic bank."""
import argparse
import json
import os
import socket
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def run(args):
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=True)
    subprocess.run([os.getenv("MVN", "./mvnw"), "-ntp", "test-compile", "dependency:build-classpath",
                    "-Dmdep.outputFile=target/study-classpath.txt"], cwd=ROOT, check=True)
    cp = "target/classes:target/test-classes:" + (ROOT / "target/study-classpath.txt").read_text().strip()
    for delay in args.delays:
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            port = sock.getsockname()[1]
        server = subprocess.Popen([sys.executable, "benchmarks/mock_bank.py", "--delay-ms", str(delay),
                                   "--port", str(port)], cwd=ROOT)
        try:
            for _ in range(100):
                if server.poll() is not None:
                    raise RuntimeError("bank failed to start")
                try:
                    with socket.create_connection(("127.0.0.1", port), timeout=.2):
                        break
                except OSError:
                    time.sleep(.03)
            else:
                raise TimeoutError("bank did not start")
            for java in args.java:
                major = subprocess.check_output([java, "-version"], stderr=subprocess.STDOUT, text=True).split('"')[1].split('.')[0]
                prefix = out / f"jdk{major}-{delay}ms-c{args.concurrency}"
                cmd = [java, "-Xmx256m", "-XX:ActiveProcessorCount=2", "-Xlog:jfr+startup=off",
                       f"-XX:StartFlightRecording=filename={prefix}.jfr,settings=profile,dumponexit=true",
                       "-cp", cp, "io.ledgersplice.IoStudy", f"http://127.0.0.1:{port}", str(args.batches),
                       str(args.repeats), str(args.concurrency)]
                data = subprocess.check_output(cmd, cwd=ROOT, text=True)
                rows = [dict(json.loads(line), delayMs=delay) for line in data.splitlines()]
                if len(rows) != 3 * args.repeats or len({r["resultDigest"] for r in rows}) != 1 or any(r["errors"] for r in rows):
                    raise ValueError("incomplete or inconsistent measurement")
                prefix.with_suffix(".jsonl").write_text("".join(json.dumps(row) + "\n" for row in rows))
                print(prefix.name, flush=True)
        finally:
            server.terminate()
            server.wait()


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("output", type=Path)
    p.add_argument("--java", nargs="+", required=True)
    p.add_argument("--delays", nargs="+", type=int, default=[10, 50, 200, 2000])
    p.add_argument("--batches", type=int, default=8)
    p.add_argument("--repeats", type=int, default=3)
    p.add_argument("--concurrency", type=int, default=4)
    run(p.parse_args())
