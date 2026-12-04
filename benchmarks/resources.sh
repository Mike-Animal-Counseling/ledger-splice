#!/bin/sh
# Linux CPU affinity and PostgreSQL/HikariCP experiments. Results and JFRs stay in OUTPUT_DIRECTORY.
set -eu
cd "$(dirname "$0")/.."
out=${1:?usage: resources.sh OUTPUT_DIRECTORY}
mkdir -p "$out"
out=$(cd "$out" && pwd)
jdk=${JDK25:?set JDK25 to a Java 25 JDK home}
java21=${JAVA21:?set JAVA21 to the Java 21 executable}
"${MVN:-./mvnw}" -ntp test-compile dependency:build-classpath -Dmdep.outputFile=target/study-classpath.txt
cp="target/test-classes:target/classes:$(cat target/study-classpath.txt)"
# Compile the original matcher alongside the current one. All other classes and JVM flags are shared.
mkdir -p "$out/original/src" "$out/original/classes"
git show 8c0efe6:src/main/java/io/ledgersplice/Matching.java > "$out/original/src/Matching.java"
"$jdk/bin/javac" --release 21 -d "$out/original/classes" "$out/original/src/Matching.java"
test -d "$out/cpu-data" || python3 benchmarks/generate.py "$out/cpu-data" --keys 10000 --seed 41
cpu1=$(python3 -c 'import os; print(min(os.sched_getaffinity(0)))')
cpu2=$(python3 -c 'import os; a=sorted(os.sched_getaffinity(0)); assert len(a)>=2; print(",".join(map(str,a[:2])))')
for cores in 1 2; do
    cpus=$cpu1
    variants='original current'
    if [ "$cores" = 2 ]; then cpus=$cpu2; variants='current original'; fi
    for variant in $variants; do
        classes=$cp
        if [ "$variant" = original ]; then classes="$out/original/classes:$cp"; fi
        name="$out/cpu-$variant-$cores"
        taskset -c "$cpus" "$jdk/bin/java" -Xms384m -Xmx384m "-XX:ActiveProcessorCount=$cores" -Xlog:jfr+startup=off \
            "-XX:StartFlightRecording=filename=$name.jfr,settings=profile,dumponexit=true" -cp "$classes" \
            io.ledgersplice.CpuStudy "$out/cpu-data" "$variant" "$cores" > "$name.jsonl"
    done
done
for j in 21 25; do
    java=$java21
    if [ "$j" = 25 ]; then java="$jdk/bin/java"; fi
    for variant in monitor lock; do
        name="$out/pin-$j-$variant"
        "$java" -Djdk.virtualThreadScheduler.parallelism=1 -Djdk.virtualThreadScheduler.maxPoolSize=1 \
            -cp "$cp" io.ledgersplice.PinStudy "$name.jfr" "$variant" > "$name.json"
    done
done
"$jdk/bin/java" -cp "$cp" io.ledgersplice.PoolStudy "$out/pool.json"
