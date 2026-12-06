# Operations and recovery

**English** · [简体中文](operations.zh-CN.md)

An instance serves one operator team and one trusted bank source. Deploy separate instances for independent teams. PostgreSQL stores the original statements and per-transaction evidence. Operators manage backups, logs, keys, and data retention.

## Run the daily service

From the repository root, start `./ledger daily` with Docker Compose v2, a POSIX shell, and OpenSSL. Sign in as `operator` at [the workbench](http://127.0.0.1:8091) using `OPERATOR_PASSWORD` in `.local/daily.env`. Use `./ledger daily status` to inspect services, `./ledger daily logs` to follow logs, and `./ledger daily stop` to stop while preserving the database. Demo and daily mode have separate credentials and volumes. The first build downloads Maven dependencies and Java images.

Compose binds the workbench to localhost, keeps PostgreSQL on its internal network, and connects as a non-superuser. Before deploying for a team, configure TLS, operator identity, key rotation, backups, retention, and alerting for the environment.

## Intake contract

Publish each sealed snapshot to `inbox/<datasetId>/`. The directory name must match the globally unique dataset ID. File intake expects `platform.csv`, `bank.csv`, and `manifest.json`. Write through temporary files and atomic renames, publishing the manifest last. Container UID 10001 needs traversal and read access. Use a dedicated group or ACL for real statements.

The manifest declares the row counts, SHA-256 hashes, completeness, coverage cutoffs, time zone, currency precision, and rule version. An empty sealed statement still needs a CSV header and a declared row count of zero. Incomplete deliveries stay `WAITING`. Invalid deliveries show `REJECTED` and can be checked on subsequent scans. After reconciliation, you can remove the delivery directory from the inbox. PostgreSQL retains the snapshot and results. Publish a correction with a new dataset ID. [Sample input](../src/main/resources/demo-v1)

In HTTP mode the producer delivers `platform.csv` and the sealed `manifest.json` for both feeds. The service fetches `statements/{datasetId}/bank.csv` from `BANK_BASE_URL` as a complete UTF-8 CSV. The SHA-256 and row count identify the bank snapshot. Keep the inbox directory until processing finishes.

A bank channel needs a compatible export or gateway with validated fields, time zones, fees, settlement states, and completeness signals. The operator configures the URL and can set a bearer token in the environment. The client sends credentials only over HTTPS. Loopback HTTP without credentials is available for tests. Redirects are treated as permanent failures.

| Variable | Default | Meaning |
|---|---|---|
| `INBOX_PATH` | `./inbox` | Host directory mounted read-only into the service. |
| `BANK_BASE_URL`, `BANK_TOKEN` | Empty | One bank source per deployment. An empty URL selects file intake. |
| `LEDGER_STRATEGY` | SEQUENTIAL | SEQUENTIAL, FIXED, or VIRTUAL. Each task handles one sealed batch. |
| `LEDGER_CONCURRENCY` | 2 | 1–8 in-flight batches per process. Validate capacity against row counts and available heap. |
| `BANK_TIMEOUT_SECONDS` | 10 | Per-request timeout including the response body. |
| `BANK_MAX_ATTEMPTS` | 5 | Total automatic attempts, persisted across restarts. |
| `BANK_DEADLINE_SECONDS` | 900 | Total window from the first claim. |
| `BANK_LEASE_SECONDS` | Request timeout + 60 s | Covers fetch, validation, and matching. Must exceed the request timeout. |
| `POLL_MS` | 15000 | Delay between completing one scan and starting the next. |

HTTP 404, 408, 429, 500, 502, 503, 504 and transport failures retry with backoff within budget. The next attempt time is persisted. A 429 additionally sets a shared bank cooldown while in-flight requests may finish. A long retry hint is capped at roughly one day. If the next attempt cannot fit within the deadline, the job fails.

The workbench shows bank job state and attempts. Authorized operators can cancel active or waiting jobs and retry failed or cancelled snapshots using CSRF-protected forms. A manual retry resets the attempt budget. `bank_job_event` stores state transitions. Each claim has a new owner token. Only the current owner can atomically commit the original inputs, results, event, and success state. A restart can resume after the old lease expires.

## Settlement calendars

Manifest v1 uses the UTC transaction time plus 24 hours. Manifest v2 adds a channel version, IANA time zone, and business-day cutoff. Include these fields with the other snapshot, currency, and feed properties.

```json
{
  "schemaVersion": 2,
  "scope": {"merchantId": "shop-a", "businessDate": "2026-03-06", "timezone": "America/New_York"},
  "calendarVersion": "partner-us-2026-v1",
  "settlementCalendar": {
    "validFrom": "2026-01-01", "validThrough": "2026-12-31",
    "businessDays": 1, "cutoff": "17:00:00", "holidays": ["2026-03-09"]
  }
}
```

The example holiday is synthetic. Count from the day after the local transaction date, skipping Saturdays, Sundays, and configured holidays. Convert the cutoff on the target date to UTC. A daylight-saving overlap uses the earlier offset and a gap follows Java's forward adjustment. Dates outside the validity window reject the delivery.

## Monitoring and troubleshooting

- `GET /actuator/health/readiness` checks the service, database, and inbox. Terminate TLS at the ingress and keep administrative endpoints and PostgreSQL on a controlled network.
- `GET /actuator/prometheus` requires operator credentials. Scrape `ledger_intake_waiting`, `ledger_intake_rejected`, `ledger_intake_oldest_wait_seconds`, and `ledger_intake_sample_timestamp_seconds`. The oldest wait is measured from the last state or reason change. If the sample timestamp stops advancing, check the database and sampler.
- `ledger_bank_request_seconds_*` records counts and durations tagged by success or error. Correlate with HikariCP, JVM, and HTTP metrics. Set alerts against observed traffic and the channel SLA.
- Use upstream scheduling to detect missing business dates. For `WAITING`, check coverage and both feeds. For `REJECTED`, check hashes and fields. Retry the remote job after correcting the channel. `GET /api/v1/ingestions/{id}/events?page=0` lists the latest 50 events.
- Export finished runs in RFC 4180 CSV, optionally filtered by classification. The cursor-based export escapes spreadsheet formula prefixes in text cells and preserves numeric differences.

## Workbench and API

| Endpoint | Purpose |
|---|---|
| `GET /`, `GET /runs/{id}` | Workbench, recent deliveries, and transaction evidence |
| `GET /api/v1/ingestions`, `GET /api/v1/runs` | Delivery and run lists, zero-based pages of 50 |
| `GET /api/v1/runs/{id}` | Snapshot metadata and classification counts |
| `GET /api/v1/runs/{id}/items?category=AMOUNT_MISMATCH&page=0` | Paged results with an optional classification filter |
| `GET /api/v1/runs/{id}/report.csv` | CSV with an optional classification filter |
| `GET /api/v1/ingestions/{id}/events` | Bank delivery attempts, cancellation, and recovery |
| `GET /actuator/health/readiness` | Service, database, and inbox readiness |
| `GET /actuator/metrics`, `GET /actuator/prometheus` | Authenticated JVM, HTTP, and database-pool metrics |

The workbench saves the selected language. The JSON API and CSV exports use English field names and classification codes.

## Backup drill

```sh
python3 ops/backup.py create .local/settlement.dump --mode daily
python3 ops/backup.py verify .local/settlement.dump --mode daily
```

Creation checks the archive table of contents and publishes it exclusively. Verification restores in a transaction to an isolated, randomly named database, checks per-run counts and manifest and CSV hashes, then removes the temporary database. Reserve enough disk for a full copy. Define off-host encrypted backups, retention, and restoration access according to RPO and RTO. Rehearse restoration before migrations and keep the previously verified image and backup for rollback.
