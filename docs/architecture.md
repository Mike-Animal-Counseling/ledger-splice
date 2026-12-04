# System architecture

**English** · [简体中文](architecture.zh-CN.md)

A reconciliation snapshot covers one merchant, one business date, and one sealed version. Spring Boot handles intake, matching, and the operator workbench in the same process. PostgreSQL stores results and the state needed to recover across process restarts.

![LedgerSplice inputs, computation, persistence, and workbench](figures/architecture.svg)

Solid arrows show business calls. Dashed arrows show job state or telemetry. A bank HTTPS gateway serves the project's CSV contract. The Stripe importer follows a file-based path and uses an independent platform ledger to reconcile payout totals. [Graphviz source](figures/architecture.dot)

## From seal to results

1. The upstream producer sets `asOf` and publishes a manifest containing row counts, coverage cutoffs, and SHA-256 hashes. The Stripe importer reads all pages of one automatic payout, checks the sum of net entries, and atomically publishes its directory. The daily service mounts the inbox read-only.
2. `Intake` polls the directories. `DeliveryExecutor` dispatches using the configured strategy and waits for a task to finish when the in-flight limit is reached. Each task handles an independent batch. All three strategies apply the same per-batch amount and classification rules.
3. File intake reads both sets of bytes. For a remote bank, PostgreSQL first grants a time-limited claim, and the HTTP request runs outside the transaction. Instances share the cooldown after HTTP 429. The worker must hold the current lease to commit.
4. `FeedReader` checks digests, row counts, scope, event consistency, and visibility. `Matching` joins the two feeds by transaction key, selects the latest platform version, and records the primary classification, late flag, and evidence. The difference is platform gross minus bank net minus fees.
5. `RunStore` writes all three original inputs, run metadata, and transaction results in one transaction. The workbench reads committed results and lets operators filter by classification, export CSV, cancel remote jobs, or request another attempt.

## State and recovery

| Situation | Visible state and recovery |
|---|---|
| Missing file or incomplete coverage | The delivery is `WAITING` and will be checked on the next scan. |
| Retryable bank request | The bank job moves from `FETCHING` to `RETRY` and can be reclaimed at its next attempt time. |
| Worker exits while processing | A new worker can reclaim the same version after the lease expires. The previous token can no longer publish. |
| Permanent error or exhausted budget | The bank job is `FAILED` and the delivery is `REJECTED`. An operator can retry after resolving the cause. |
| Operator cancellation | The bank job becomes `CANCELLED` and the active attempt loses ownership. |
| Successful reconciliation | The bank job is `DONE`, the delivery is `COMPLETED`, and all results become visible together. |
| Database pool exhaustion | Connection acquisition fails within its timeout. A later scan retries. Readers see results only after commit. |

On replay, the service compares the delivery ID and manifest hash. An identical replay reuses the results. A correction uses a new ID so both snapshots remain auditable. Cancellation and retry apply to remote statement intake. A deployment is scoped to one operator team and one trusted gateway. [Architecture decision](decisions/0001-reconciliation.md) · [Intake and operations](operations.md)

## Code entry points

| Responsibility | Implementation |
|---|---|
| Scheduling and limits | [Intake](../src/main/java/io/ledgersplice/Intake.java), [DeliveryExecutor](../src/main/java/io/ledgersplice/DeliveryExecutor.java) |
| Leases, retries, and cooldown | [BankJobs](../src/main/java/io/ledgersplice/BankJobs.java), [BankClient](../src/main/java/io/ledgersplice/BankClient.java) |
| Reconciliation and atomic publish | [Matching](../src/main/java/io/ledgersplice/Matching.java), [RunStore](../src/main/java/io/ledgersplice/RunStore.java) |
| Workbench and API | [Templates](../src/main/resources/templates), [API](../src/main/java/io/ledgersplice/Api.java) |
| Same-database comparison | [FULL JOIN baseline](../src/main/resources/sql/baseline.sql) |
