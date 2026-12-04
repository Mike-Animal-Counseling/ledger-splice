# LedgerSplice

**English** · [简体中文](README.zh-CN.md)

LedgerSplice reconciles payment ledgers with bank settlement statements using sealed snapshots, bounded virtual threads, and PostgreSQL. Its operator workbench and JSON API expose transaction-level differences and the evidence behind them.

On Java 25 with 200 ms of simulated bank latency, eight batches ran at median rates of 4.82 batches/s sequentially, 18.92 with a four-thread fixed pool, and 19.05 with four virtual-thread tasks in flight. A separate 10,000-key test checked every classification, amount difference, and late flag. [Load curves, JFR, and experiment conditions](docs/load-study.md)

## Architecture

![File and Stripe inputs, bounded Java workers, bank HTTP, PostgreSQL, and the operator workbench](docs/figures/architecture.svg)

The service fetches and matches statements in the background. Operators can inspect evidence, export differences, and recover failed bank jobs. Bank requests run outside database transactions. A lease is checked at commit time to prevent stale workers from publishing results. [Architecture and state transitions](docs/architecture.md) · [Architecture decision](docs/decisions/0001-reconciliation.md)

## Quick start

Use Docker Compose v2, a POSIX shell, and OpenSSL. The Stripe importer and full verification suite also use Python 3.11+. The first build downloads Maven dependencies and Java images.

| Mode | Command | Local workbench | Input |
|---|---|---|---|
| Demo | `./ledger demo` | http://127.0.0.1:8090 | Bundled synthetic statements |
| Daily | `./ledger daily` | http://127.0.0.1:8091 | Scans the read-only `inbox/` every 15 seconds |

Sign in as `operator` with the `OPERATOR_PASSWORD` generated in `.local/demo.env` or `.local/daily.env`. Each mode has its own database volume and credentials. Use `./ledger daily status`, `./ledger daily logs`, and `./ledger daily stop` to inspect, follow logs, or stop it while preserving data. Set `INBOX_PATH` to change the inbox and `POLL_MS` to change the interval.

The workbench opens in English. Select **简体中文** or **English** in the header to change languages. The browser remembers your choice. The JSON API and CSV exports keep their existing English field names and codes.

Open `demo-v1` to see five matches and one example of each of the seven other classifications. Filter by **Amount mismatch** to inspect T04. Its platform gross is 10,000, the bank net is 9,600, and the fee is 300, leaving a difference of 100 minor units. T09 is an identical event replay. T05 has distinct, duplicate settlement records.

## Deliver daily statements

Export or synchronize a sealed merchant and business-date snapshot into `inbox/<datasetId>/`. The directory must match the globally unique manifest ID. The service can ingest both local statements or fetch the bank statement from a compatible HTTPS gateway once the platform file and manifest are ready.

1. Write `platform.csv` and `bank.csv` through temporary files and atomic renames. Publish `manifest.json` last in the same way. Container UID 10001 needs directory traversal and read access. Use a dedicated group or ACL for real statements.
2. Declare both row counts, SHA-256 hashes, completeness, coverage cutoff, time zone, currency precision, and rules. Incomplete deliveries are `WAITING`. Validation failures are `REJECTED` and reviewed on later scans. A sealed zero-row statement still needs its CSV header and a manifest that declares zero rows.
3. Use a new directory and `datasetId` for corrections. One transaction stores the original inputs and per-transaction results. Scans can retry after an interruption. PostgreSQL uniqueness keeps concurrent deliveries of the same snapshot from creating a duplicate run.
4. Once a snapshot is committed, its directory can leave the inbox. The database retains the audit record and the most recent observable state for each delivery.

```sh
mkdir -p inbox/demo-v1
install -m 644 src/main/resources/demo-v1/platform.csv inbox/demo-v1/platform.csv
install -m 644 src/main/resources/demo-v1/manifest.json inbox/demo-v1/manifest.json
# The workbench shows the pending delivery until the bank statement arrives.
install -m 644 src/main/resources/demo-v1/bank.csv inbox/demo-v1/bank.csv
```

[Sample manifest and statements](src/main/resources/demo-v1) · [Expected classifications](src/test/resources/expected.csv)

## Rules and capacity

Identical events from one source collapse to one row. Conflicting data for the same event ID rejects the delivery. The platform uses the highest version visible at the cutoff. Across both feeds, the matcher checks for duplicates, missing platform records, status conflicts, pending or missing bank records, currency mismatches, differences, and matches in that order. A settled record past its due date is flagged late. Amounts use integer minor units and differences use arbitrary-precision integers.

Each CSV is limited to 20,000 rows and 8 MiB. Manifest v1 uses UTC plus 24 hours. Manifest v2 supports channel calendars, time zones, holidays, and settlement cutoffs. Runs use sequential execution, a fixed pool, or virtual threads with a configurable in-flight limit. Split settlements, real channel field mappings, and organization identity need review before rollout. [Remote intake and settlement calendars](docs/operations.md) · [HTTP and PostgreSQL baseline measurements](docs/performance.md)

## Workbench and operations

| Endpoint | Purpose |
|---|---|
| `GET /`, `GET /runs/{id}` | Runs, recent deliveries, classification filters, amounts, and evidence |
| `GET /api/v1/ingestions`, `GET /api/v1/runs` | Lists with zero-based pagination and 50 rows per page |
| `GET /api/v1/runs/{id}` | Run metadata and classification counts |
| `GET /api/v1/runs/{id}/items?category=AMOUNT_MISMATCH&page=0` | Transaction results with an optional category |
| `GET /api/v1/runs/{id}/report.csv` | CSV export with an optional category |
| `GET /api/v1/ingestions/{id}/events` | Bank delivery attempts, cancellations, and recovery |
| `GET /actuator/health/readiness` | Application, database, and inbox readiness |
| `GET /actuator/metrics`, `GET /actuator/prometheus` | Authenticated JVM, HTTP, and connection-pool metrics |

Compose binds the application to localhost and keeps PostgreSQL on its internal network. The application uses a non-superuser database role. For team use, configure TLS at the ingress, identity, key rotation, backups, retention, and alerting. Monitor readiness and queue status, and use upstream scheduling alerts to catch business dates that never arrive.

Run `python3 ops/backup.py create .local/settlement.dump` to back up the daily database. Run `python3 ops/backup.py verify .local/settlement.dump` to restore into a temporary database and check statement hashes and per-run counts. [Operations and recovery](docs/operations.md)

## Develop and verify

The runtime targets Java 25 and the build supports Java 21. The stack uses Spring Boot 4, PostgreSQL 17, Flyway, and JDBC. Full verification needs JDK 21+ and Docker.

```sh
./mvnw verify
python3 -m unittest discover -s adapters/stripe/tests
python3 benchmarks/test_mock_bank.py
```

Tests cover reference results, concurrent replay, incomplete and empty statements, rollback, corrections, and authenticated API and workbench routes. The launcher uses Maven Wrapper when a local JDK 21+ is available and a multi-stage image otherwise. To package a verified JAR, run `LEDGER_BUILD_TARGET=prebuilt ./ledger demo`.

Try `python3 benchmarks/matrix.py target/quick --java "$JAVA_HOME/bin/java" --delays 50 --batches 4 --repeats 2` to produce JSONL measurements and a JFR recording. [Acceptance and reproduction](docs/acceptance.md)

## Stripe Sandbox

Run `./ledger stripe example` and `./ledger daily` to reconcile the sample payout, fees, and refund. With your own test account, `./ledger stripe import` fetches a specified payout and `./ledger stripe sync` processes a queue of sealed platform batches. [Stripe Sandbox guide](docs/stripe-sandbox.md)

## Contributing and license

The original project code and documentation are available under the MIT License. Apache Maven Wrapper scripts retain their Apache License 2.0 notices. Runtime dependencies retain their respective licenses. [MIT License](LICENSE) · [Maven Wrapper license](licenses/maven-wrapper-LICENSE.txt) · [Third-party notices](licenses/maven-wrapper-NOTICE.txt)

[Contributing guide](CONTRIBUTING.md) · [Security reporting](SECURITY.md)
