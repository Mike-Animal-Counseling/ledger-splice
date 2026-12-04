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

## Full-batch reconciliation

1. Start `./ledger daily`, then generate a new delivery with `python3 benchmarks/generate.py inbox/acceptance-10k --keys 10000 --seed 41`. The generator publishes the complete directory atomically. Its `expected.csv` serves as the comparison reference.
2. In the workbench, export the batch with **All** classifications selected. Alternatively, use operator credentials to download `GET /api/v1/runs/{id}/report.csv`.
3. Run `python3 benchmarks/check_report.py inbox/acceptance-10k/expected.csv <exported-csv>` to check keys, duplicate or missing rows, classification, difference, and late flag.
4. Run a backup and restore drill on an isolated database and compare counts and hashes. [Operations guide](operations.md)

## Performance checks

Sequential execution, a fixed pool, and virtual threads reuse the same HTTP client and matcher. The SQL comparison uses the same input and checks every key. Recorded experiments cover 10 ms to 2 s of latency, bank rate limits, database pool saturation, JFR, and matcher optimization. [Report and commands](load-study.md)

## Stripe Sandbox acceptance

Run `python3 -m unittest discover -s adapters/stripe/tests -v` to verify pagination, payout totals, separate fees, replay, rate limits, and snapshot preservation after failure. The Java integration test submits `./ledger stripe example`, scans twice to confirm one run, and exports the matched charge and negative refund through authenticated endpoints. The fixture uses local responses. External verification requires a Stripe test key, an eligible payout, and an independent platform ledger. [Stripe Sandbox guide](stripe-sandbox.md)
