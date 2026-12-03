#!/bin/sh
# Start mock_bank.py separately. JAVA_BIN may select a Java 21 or 25 runtime.
set -eu
cd "$(dirname "$0")/.."
out=${1:?usage: study.sh OUTPUT_DIRECTORY}
mkdir -p "$out"
"${MVN:-./mvnw}" -B -ntp test-compile dependency:build-classpath -Dmdep.outputFile=target/study-classpath.txt >&2
"${JAVA_BIN:-java}" -Xmx256m -XX:ActiveProcessorCount=2 \
  "-XX:StartFlightRecording=filename=$out/io.jfr,settings=profile,dumponexit=true" \
  -Xlog:jfr+startup=off -cp "target/classes:target/test-classes:$(cat target/study-classpath.txt)" \
  io.ledgersplice.IoStudy "${BANK_STUDY_URL:-http://127.0.0.1:18088}" "${BATCHES:-24}" "${REPEATS:-5}" "${CONCURRENCY:-4}" > "$out/results.jsonl"
git rev-parse HEAD > "$out/revision.txt"
