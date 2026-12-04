# Concurrency, backpressure, and JVM experiments

**English** · [简体中文](load-study.zh-CN.md)

Bank response time and the number of in-flight requests constrain throughput in the remote workload. With pre-parsed in-memory inputs, per-core capacity and the cost of generating evidence become measurable. The experiments below cover HTTP, CPU, database connections, and virtual-thread scheduling. [Transaction-level verification](acceptance.md)

## Environment and measurement scope

The host ran Debian 13 on an AMD EPYC 9V74 with a two-core container quota and an 8 GiB memory limit. The runtimes were OpenJDK 21.0.13 and Temurin 25.0.5.1. The HTTP client and Mock Bank shared a host. The client used a 256 MiB heap limit and the JFR profile configuration. The matcher used a fixed 384 MiB heap, Linux CPU affinity, and the corresponding JVM processor count. PostgreSQL 17 ran in a separate Testcontainers instance for the connection-pool experiment.

The I/O curve used the business implementation in `8c0efe6`. The matcher optimization and resource experiments are in `4e398ad`. Throughput uses wall-clock completion time. Measurements follow warm-up, and both parallel strategies use equal in-flight limits. P99 is close to the maximum for small samples. The dataset is synthetic. Host sharing, JIT compilation, GC, and sampling affect variability. Validate production SLAs against the intended deployment.

## Bank latency curve

Each round runs eight independent batches of 12 keys each. There is one warm-up round and three measured rounds with rotating strategy order. The table shows median batches per second and the graph shades the measured minimum and maximum. Each run includes HTTP, CSV validation, matching, and verification against expected results. Database commits are outside the measurement.

| Fixed delay | JDK 21 Sequential | JDK 21 Fixed | JDK 21 Virtual | JDK 25 Sequential | JDK 25 Fixed | JDK 25 Virtual |
|---|---:|---:|---:|---:|---:|---:|
| 10 ms | 68.25 | 200.78 | 207.59 | 71.66 | 208.76 | 214.31 |
| 50 ms | 17.73 | 65.67 | 65.98 | 17.85 | 67.00 | 66.43 |
| 200 ms | 4.76 | 19.02 | 19.00 | 4.82 | 18.92 | 19.05 |
| 2,000 ms | 0.50 | 1.98 | 1.99 | 0.50 | 1.99 | 1.99 |

![Throughput versus simulated bank delay by execution strategy and JDK](figures/io-latency.png)

At two seconds of latency with four requests in flight, throughput is limited to about two batches per second. Both parallel strategies approached that limit. Changing concurrency had a larger effect than changing the thread model in this workload. Raw samples include P50/P95/P99, CPU time, heap, GC time, errors, and result digests. A separate 200 ms, concurrency-4 run measured peak process RSS at 156.0 MiB on Java 21 and 156.1 MiB on Java 25 using Linux VmHWM. The highest sampled heap usage was 68.2 MiB and 51.4 MiB respectively. [Latency samples](../benchmarks/results/release/io.jsonl) · [Memory samples](../benchmarks/results/release/memory.jsonl)

### Parallelism limits

Java 25, 200 ms latency, eight batches, three rounds, and a two-core quota were held fixed. Both parallel strategies used the same limit in each comparison.

| In-flight limit | 1 | 2 | 4 | 8 |
|---|---:|---:|---:|---:|
| Fixed pool, batches/s | 4.75 | 9.64 | 19.14 | 36.59 |
| Virtual threads, batches/s | 4.80 | 9.38 | 19.21 | 37.52 |

A limit of eight admits the entire round at once. Each round contains only eight batches. [Measurements at each limit](../benchmarks/results/release/worker-sweep.jsonl)

### Bank rate limiting and first-attempt latency

The production HTTP client called a local bank with two concurrent slots and a fixed 100 ms delay. Java 25 dispatched 16 batches per round with virtual threads. The experiment warmed up once, then measured five rounds, alternating configuration order. With eight requests in flight, 66 of 80 first attempts received HTTP 429. With two in flight, all 80 succeeded. Median per-round first-attempt P99 was 1,135.1 ms and 110.7 ms respectively. The higher latency includes local connection and listener queuing. Both samples exclude retry delays. Separate integration tests cover Retry-After and the shared cooldown. [First-attempt samples](../benchmarks/results/release/bank-pressure.jsonl)

## Database connection pressure

HikariCP starts with two connections and a 250 ms acquisition timeout. Each task holds a connection with PostgreSQL `pg_sleep(0.15)` and verifies its returned task ID. The experiment alternates limits of two and eight across five rounds of 16 attempts per configuration and checks that a valid connection remains available after each round.

| In flight | Timeouts / acquisitions | Median acquisition P95 | Median successes/s |
|---|---:|---:|---:|
| 8 | 40 / 80 | 251.41 ms | 13.17 |
| 2 | 0 / 80 | 0.11 ms | 13.05 |

With the lower limit, tasks wait before the executor submits them. Connection timeouts dropped and success throughput stayed close to 13 requests/s. This experiment uses a short timeout to make saturation visible. The daily service defaults to six connections and five seconds for acquisition. Bank HTTP waits release database connections. An integration test exhausts the service's pool and checks that releasing connections allows the next scan to publish a single complete run. [Connection-pool samples](../benchmarks/results/release/pool.json)

## Matcher CPU and optimization

A 10,000-key statement generated with seed 41 is parsed and checked against independent expected results before timing. Each round executes 16 full matches on the same input and includes evidence generation and worker completion. Each strategy gets three warm-up rounds and five measured rounds. Linux `taskset` restricts the process to one or two logical CPUs. Full results are checked after each round, and both implementations have identical result digests across all tested configurations.

| Available CPUs | Matcher | Sequential | Fixed | Virtual |
|---|---|---:|---:|---:|
| 1 | Original | 616.3 | 617.4 | 565.3 |
| 1 | Current | 880.1 | 1,014.6 | 1,050.2 |
| 2 | Original | 918.9 | 1,376.1 | 1,375.7 |
| 2 | Current | 1,181.2 | 2,047.2 | 2,166.7 |

Values are median thousands of business keys per second for in-memory matching, including allocation, compilation, and GC. In the original two-core run, 97 of 432 matching stack samples passed through `Formatter` and 111 passed through streams. The original parsed a format string for each matched transaction and constructed a stream even for a single platform candidate. The current version concatenates integer evidence fields directly and takes a direct path for zero or one candidate. Multiple candidates still use the highest-version and tie rules. In the current run, 0 of 313 matching samples passed through `Formatter` and 69 through streams. Stack categories can overlap and sample counts are insufficient to infer absolute durations. The two-core sequential median rose from 918.9 to 1,181.2 thousand keys/s. Grouping and tree structures remain visible on CPU. [Matcher samples](../benchmarks/results/release/cpu.jsonl) · [Stack counts](../benchmarks/results/release/cpu-stacks.json) · [JFR recordings](../benchmarks/results/release/profiles)

## Carrier pinning on Java 21 and 25

Eight virtual threads share one carrier. Each thread blocks for 50 ms inside its own independent lock. Using separate locks removes lock contention between tasks. Each configuration gets one warm-up and three measured rounds. Event counts include warm-up and use a one millisecond threshold.

| JDK | Lock | Median of three rounds | VirtualThreadPinned events |
|---|---|---:|---:|
| 21 | synchronized | 402.9 ms | 32 |
| 21 | ReentrantLock | 51.0 ms | 0 |
| 25 | synchronized | 50.7 ms | 0 |
| 25 | ReentrantLock | 51.8 ms | 0 |

The Java 21 recording shows `Thread.sleep` while holding a monitor. The same code on Java 25 finishes in roughly one wait period, consistent with JEP 491. Both earlier HTTP recordings had zero pinning events. This isolated reproduction identifies a specific pinning condition. [JEP 491](https://openjdk.org/jeps/491) · [Recorded values](../benchmarks/results/release/pin.json) · [JFR event](../benchmarks/results/release/profiles/pin21.jfr)

![First Java 21 VirtualThreadPinned event and its application stack](figures/jfr-pinned.png)

## Reproduce the experiments

Run from the repository root. The CPU experiment needs Linux, at least two logical CPUs, Python 3, Docker, and both JDKs. Compile with JDK 25 and leave disk space for the Testcontainers PostgreSQL image and its temporary volume.

```sh
export JDK25=/path/to/jdk25
export JAVA21=/path/to/jdk21/bin/java
export JAVA_HOME="$JDK25"
export PATH="$JAVA_HOME/bin:$PATH"
python3 benchmarks/matrix.py target/curve --java "$JAVA21" "$JDK25/bin/java"
for cap in 1 2 4 8; do
  python3 benchmarks/matrix.py target/sweep --java "$JDK25/bin/java" --delays 200 --concurrency "$cap"
done
benchmarks/resources.sh target/resource-study
JAVA_BIN="$JDK25/bin/java" benchmarks/bank-pressure.sh target/bank-pressure.jsonl
jfr view hot-methods target/resource-study/cpu-original-2.jfr
jfr print --events jdk.VirtualThreadPinned target/resource-study/pin-21-monitor.jfr
```

`resources.sh` compiles the original matcher from Git commit `8c0efe6`. Both versions share the same driver, input, and JVM arguments. Use a checkout whose history contains that commit. The original 50 ms runs, SQL load and query times, and JFR wait stacks are documented separately. [Baseline report](performance.md)
