# Local bank I/O and SQL baselines

**English** · [简体中文](performance.zh-CN.md)

The extended experiments cover 10 ms to 2 s of bank latency, concurrency limits, CPU affinity, database pool saturation, and pinning on two JDKs. [Extended experiments and samples](load-study.md)

A local HTTP server serves the same 12-key fixture with a fixed 50 ms delay per request. The production HTTP client, CSV validator, matcher, and executor process 24 independent statements per round. Each strategy warms up once and runs five measured rounds with rotating order. The fixed pool and virtual threads are limited to four in-flight batches. Each result matches the reference.

| JDK | Strategy | Median batches/s | Min–max across five rounds | Median per-round P95 |
|---|---|---:|---:|---:|
| 21 | Sequential | 18.25 | 17.30–18.67 | 57.25 ms |
| 21 | Fixed pool | 70.99 | 68.76–73.09 | 57.86 ms |
| 21 | Virtual threads | 66.12 | 63.38–71.90 | 63.68 ms |
| 25 | Sequential | 18.44 | 18.22–18.80 | 56.40 ms |
| 25 | Fixed pool | 69.68 | 65.06–73.06 | 61.30 ms |
| 25 | Virtual threads | 70.99 | 63.52–73.82 | 59.59 ms |

The tested revision is `78c3ba2`. The AMD EPYC 9V74 host provides a two-core CPU quota and an 8 GiB container memory limit. The client used a 256 MiB heap and two available processors on OpenJDK 21.0.13 and Temurin 25.0.5.1. The client and Mock Bank shared a host. The raw samples contain CPU, GC, heap, P50/P95/P99, errors, and digests. [Java 21 samples](../benchmarks/results/jdk21-50ms.jsonl) · [Java 25 samples](../benchmarks/results/jdk25-50ms.jsonl)

## Where threads wait

The Java 25 recording contains 1,514 ThreadPark events. The nearest application stack frame was `BankClient.fetch` in 288 events and `DeliveryExecutor.dispatch` in 76. Sequential runs finished one batch every 54 ms, close to the injected delay. At four concurrent tasks, both parallel strategies overlap waits and their five-round throughput ranges overlap. Both recordings had zero VirtualThreadPinned events. This workload alone cannot characterize lock contention in other workloads or establish a JDK performance advantage.

Task latency spans worker start to match completion. Throughput uses the entire round's wall-clock time. PostgreSQL commit, production networks, and real bank limits are outside this experiment. Include database writes, upstream delivery timing, retry budgets, and queue wait in deployment capacity checks.

## Reproduce the I/O baseline

```sh
python3 benchmarks/mock_bank.py --port 18088 --delay-ms 50
# In a second terminal, compile with a supported JDK and select the runtime with JAVA_BIN.
JAVA_BIN=/path/to/jdk21/bin/java benchmarks/study.sh target/study21
JAVA_BIN=/path/to/jdk25/bin/java benchmarks/study.sh target/study25
jfr summary target/study25/io.jfr
jfr print --events jdk.ThreadPark --stack-depth 24 target/study25/io.jfr
```

Set `BATCHES`, `REPEATS`, and `CONCURRENCY` to tune a run. Mock Bank provides fixed delays, seeded jitter, early HTTP 429/503 responses, Retry-After, and a concurrency cap. Fault injection is used for recovery tests. The benchmark stops on an error.

## Same-database baseline for 10,000 keys

The SQL baseline uses a PostgreSQL FULL JOIN on normalized snapshots. Integration tests compare classification, difference, and late flag with Java for every key. The SQL query uses the v1 calendar. [SQL query](../src/main/resources/sql/baseline.sql)

The input is one synthetic v1 snapshot with 10,000 business keys and seed 41. After one warm-up, five runs on PostgreSQL 17.12 created temporary tables and loaded verified records through JDBC batching. Median load time was 163.0 ms. Matching with FULL JOIN, sorting, and fetching all rows took a median of 52.5 ms. Every key and result matched Java in all five rounds. Timing starts with table creation and excludes file reading, container startup, and production writes. [Raw samples](../benchmarks/results/postgresql-10k.json)

```sh
python3 benchmarks/generate.py target/sql-10k --keys 10000 --seed 41
benchmarks/sql.sh target/sql-10k target/sql-10k-results.json
```
