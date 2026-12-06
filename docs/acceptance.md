# Acceptance and reproduction

**English** · [简体中文](acceptance.zh-CN.md)

The acceptance environment uses synthetic data, one operator team, one bank endpoint, and PostgreSQL 17. Before onboarding a channel, validate field mappings, its calendar, peak capacity, identity, and backup requirements.

| Check | Verified behavior |
|---|---|
| Upgrade | Flyway migrates a database with a v1 snapshot. The original 12 results remain queryable. New runs retain their source and strategy. |
| Amounts and classifications | Compared classifications, integer differences, and late flags for 12 hand-written cases and 10,000 generated keys. Checked every row across CSV export pages. |
| Automatic intake | Missing bank coverage waits, sealed zero-row statements are accepted, and concurrent replay produces one run. |
| Recovery | Killing a JVM mid-download lets a second process reclaim its lease and produce one run. Tests cover stale workers, rolled-back writes, cancellation, and retries. |
| Failure budgets | HTTP 429 shares a cooldown. HTTP 503, timeouts, and partial responses retry within budget. Releasing exhausted database connections lets the next scan succeed. Authorization, oversized payload, and validation errors are observable. |
| Observability | Both modes expose a workbench, paginated API, readiness probe, and authenticated metrics. Remote jobs record transitions. |
| Backup and restore | An isolated restore verified two runs, 10,012 results, and all source and manifest hashes. |
| Workbench languages | A fresh browser receives English even with a Chinese request preference. Switching to Simplified Chinese keeps the current run, filter, and page. The saved choice applies to later navigation and English can be restored. CSV classification codes remain stable. |

## Functional checks

Run `./mvnw verify` from the repository root. The integration suite uses PostgreSQL through Testcontainers and runs a child process with the same JDK. It exercises the workbench, authentication, HTTP, transactions, and process recovery through their normal entry points.

To check the demo, start `./ledger demo` and open `demo-v1`. It contains five matches and one example of each of the other seven classifications. For T04, subtract 9,600 net and 300 in fees from the 10,000 gross to get a difference of 100 minor units. Switch between English and Simplified Chinese on that filtered page. [Expected results](../src/test/resources/expected.csv)

The launcher packages with Maven Wrapper if a local JDK 21+ is available and builds in Docker otherwise. Run `LEDGER_BUILD_TARGET=prebuilt ./ledger demo` to use an already built JAR. The standalone Python checks are `python3 -m unittest discover -s adapters/stripe/tests` and `python3 benchmarks/test_mock_bank.py`.

## Full-batch reconciliation

1. Start `./ledger daily`, then generate a new delivery with `python3 benchmarks/generate.py inbox/acceptance-10k --keys 10000 --seed 41`. The generator publishes the complete directory atomically. Its `expected.csv` serves as the comparison reference.
2. In the workbench, export the batch with **All** classifications selected. Alternatively, use operator credentials to download `GET /api/v1/runs/{id}/report.csv`.
3. Run `python3 benchmarks/check_report.py inbox/acceptance-10k/expected.csv <exported-csv>` to check keys, duplicate or missing rows, classification, difference, and late flag.
4. Run a backup and restore drill on an isolated database and compare counts and hashes. [Operations guide](operations.md)

## Performance checks

Sequential execution, a fixed pool, and virtual threads reuse the same HTTP client and matcher. The SQL comparison uses the same input and checks every key. Recorded experiments cover 10 ms to 2 s of latency, bank rate limits, database pool saturation, JFR, and matcher optimization. [Report and commands](load-study.md)

## Windows acceptance, December 4, 2026

The packaged application ran with Java 25 and an isolated PostgreSQL 17 instance. The December 4 checks launched the JAR directly with the `demo` and `daily` Spring profiles because that session could not reach the Docker engine. GitHub Actions runs the Testcontainers suite on Java 21 and 25.

| Check | Observation |
|---|---|
| Demo | A new session with a Chinese browser language preference opened in English. Both language switches worked, the amount filter remained selected, and the next page used the saved preference. All 12 CSV results matched the reference. |
| File intake | A batch with a missing bank file stayed `WAITING`. Publishing the bank file made all 12 expected results available through the normal scan and CSV export. |
| Sustained intake | Published 31 sealed batches with 2,000 keys each, one every four seconds over 120.34 s. The last result became visible after 131.73 s. All 62,000 keys matched their expected classification, amount difference, and late flag. Zero batches failed and the largest observed backlog was four. |
| Visibility latency | From atomic directory publication to first appearance in the authenticated runs API, median was 8.08 s, p95 was 15.12 s, and maximum was 15.59 s. The default poll delay was 15 s with sequential matching. The observed workload was approximately 500 incoming keys/s. |
| Retry and restart | A simulated HTTP 503 retried automatically and produced one run. In a separate daily-mode recovery check, the process was terminated during a bank fetch and four more batches were delivered during downtime. With a 12 s lease and 500 ms polling, the interrupted batch was visible 13.75 s after termination. All six batches produced one complete 12-row export each, with no missing or duplicate results. |
| Stripe sample | The Python adapter suite passed all 10 tests. The example produced a matched charge and a matched refund with zero differences and a net payout of 7,700 cents. The two mock-bank tests also passed. |

To reproduce the sustained run, generate 31 datasets with `benchmarks/generate.py` using 2,000 keys and seeds 2100 through 2130. Stage them on the same filesystem as the inbox. Atomically rename one into the inbox every four seconds. Poll `GET /api/v1/runs` for the first visible result and calculate backlog as published batches minus visible batches. Compare each CSV export with that batch's `expected.csv` using `benchmarks/check_report.py`. The observed rate applies to this workload and machine. A longer run with channel-specific inputs is still needed to establish production capacity.

## Docker Compose acceptance, December 6, 2026

Both `LEDGER_BUILD_TARGET=prebuilt ./ledger demo` and `LEDGER_BUILD_TARGET=prebuilt ./ledger daily` reached readiness on Windows Docker Desktop. The demo passed the same language and 12-row CSV checks. Daily mode picked up a bank file after an incomplete delivery, then imported and reconciled the bundled Stripe example.

The daily service accepted 21 more sealed batches of 2,000 keys, one every four seconds for 80.38 s. The app container was restarted after batch 11 while delivery continued. Two batches were published while the API was unavailable, and the runs API responded again 9.09 s after the restart began. All 42,000 exported results matched their references. Each batch produced one run and the failure count was zero.

The last result became visible at 83.84 s after the first publication. Median visibility latency was 11.11 s, p95 was 18.33 s, and maximum was 22.24 s. The largest observed backlog was six batches. These measurements include the restart.

## Stripe Sandbox acceptance

Run `python3 -m unittest discover -s adapters/stripe/tests -v` to verify pagination, payout totals, separate fees, replay, rate limits, and snapshot preservation after failure. The Java integration test submits `./ledger stripe example`, scans twice to confirm one run, and exports the matched charge and negative refund through authenticated endpoints. The fixture uses local responses.

Official Stripe Sandbox verification is pending. This environment had no `STRIPE_TEST_KEY`, and an eligible paid automatic payout with completed reconciliation and a corresponding independent platform ledger were unavailable for the check. [Stripe Sandbox guide](stripe-sandbox.md)
