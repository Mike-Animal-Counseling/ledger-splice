#!/bin/sh
# Starts a loopback mock, checks first attempts, then stops only the process it launched.
set -eu
cd "$(dirname "$0")/.."
out=${1:?usage: bank-pressure.sh OUTPUT_JSONL}
java=${JAVA_BIN:-java}
"${MVN:-./mvnw}" -ntp test-compile dependency:build-classpath -Dmdep.outputFile=target/study-classpath.txt
port=$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1])')
python3 benchmarks/mock_bank.py --port "$port" --max-active 2 --delay-ms 100 &
pid=$!
trap 'kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true' EXIT
python3 - "$port" "$pid" <<'PY'
import os,socket,sys,time
for _ in range(100):
    os.kill(int(sys.argv[2]), 0)
    try:
        with socket.create_connection(("127.0.0.1",int(sys.argv[1])),timeout=.2):
            break
    except OSError:
        time.sleep(.03)
else:
    sys.exit("mock failed to start")
PY
"$java" -XX:ActiveProcessorCount=2 -Xmx256m -cp "target/classes:target/test-classes:$(cat target/study-classpath.txt)" \
    io.ledgersplice.BankPressureStudy "http://127.0.0.1:$port" > "$out"
