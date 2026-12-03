#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
dataset=${1:?usage: sql.sh DATASET_DIRECTORY OUTPUT_JSON}
output=${2:?usage: sql.sh DATASET_DIRECTORY OUTPUT_JSON}
"${MVN:-./mvnw}" -B -ntp test-compile dependency:build-classpath -Dmdep.outputFile=target/study-classpath.txt
"${JAVA_BIN:-java}" -Xmx256m -XX:ActiveProcessorCount=2 \
  -cp "target/classes:target/test-classes:$(cat target/study-classpath.txt)" \
  io.ledgersplice.SqlStudy "$dataset" "$output"
