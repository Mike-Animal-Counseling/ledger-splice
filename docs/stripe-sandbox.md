# Reconcile Stripe Sandbox payouts

**English** · [简体中文](stripe-sandbox.zh-CN.md)

The Python 3.11+ adapter reads an automatic payout and all its balance transactions, then places them alongside an independent platform ledger in the inbox. The daily service discovers the delivery on its normal scan. Results appear in the workbench, API, and CSV. Use file mode with `BANK_BASE_URL` empty. If the service sets `INBOX_PATH`, pass the same host path to the importer with `--inbox`.

## Verify without an account

```sh
./ledger stripe example
./ledger daily
```

Open `stripe-example-po_Example`. The bundled sample replays two JSON pages and uses a separate CSV for the two platform records. Charge `ch_Example` has a gross of 10,000 cents, a fee of 300, and a net of 9,700. Refund `re_Example` has a gross and net of −2,000. Both differences are zero and the payout is 7,700 cents. A rerun verifies the published files. Use `--inbox` to inspect a temporary output directory.

## Use your own Sandbox

1. Set `STRIPE_TEST_KEY` in the importer environment. Prefer a restricted test key with read access to Payouts and Balance Transactions. The client makes GET requests to `api.stripe.com`, pins version `2024-06-20`, and rejects redirects.
2. Choose a paid automatic payout with test transactions and `reconciliation_status=completed`. Stripe's payout filter can retrieve transactions for automatic payouts. Its readiness event is `payout.reconciliation_completed`. [Stripe payout reconciliation](https://docs.stripe.com/payouts/reconciliation)
3. Export the sealed `platform.csv` and `request.json` into one directory. Generate `platformSHA256` and `platformRows` upstream, excluding the header from the row count. Use the expected UTC payout arrival date as `businessDate` for the entire batch, including transactions spanning several dates. `asOf` is the platform's UTC cutoff and must cover the Stripe availability dates. The importer reads the payout state returned by Stripe at request time. [Platform request example](../adapters/stripe/example/request.json)
4. Run the importer from the repository root. The service discovers the batch as `stripe-po_…`. An identical replay is safe. Different contents for an already published payout produce an error and preserve the published snapshot.

```sh
./ledger stripe import /path/to/sealed-platform-batch
```

Keep the original `ch_` charge ID and a distinct `re_` ID for each refund. Use separate `CAPTURED` rows for completed charges and refunds, with a negative `gross_minor` for refunds. Missing transactions and amount differences appear in the workbench. Use the existing headers. The older ledger format continues to enforce nonnegative amounts.

## Scheduled intake

Write both files to a staging directory and atomically rename it to `po_…/` under the queue. Run the following command from an existing scheduler or after the platform closes its ledger. Pass the test key in the scheduler environment.

```sh
./ledger stripe sync /path/to/sealed-queue --inbox /path/to/ledger-inbox
```

A scan processes newly sealed directories. It verifies previously published directories locally and skips their network calls. Unfinished payouts, paging failures, and checksum conflicts produce a nonzero exit code and can be retried. HTTP 401, 403, or 429 stops further requests for that scan. The three output files are published atomically on one filesystem. The platform supplies the exact payout ID for each import.

## Field mapping

| Stripe field or type | Meaning |
|---|---|
| `charge`, `refund` | `source` is the business key. Signs are preserved and each refund has its own ID. |
| `amount`, `net`, `fee` | Values are in minor units. The importer checks `amount = net + fee` per row and the matcher compares the platform gross. |
| `stripe_fee` | A standalone expense uses its balance transaction `txn_` ID. The platform can supply the corresponding ledger row. |
| `available_on` | Time funds become available in the Stripe balance. The workbench flags lateness after 24 hours from the platform transaction time. Actual bank arrival requires a separate bank statement. |
| `payout.balance_transaction` | If the payout's own debit appears in the results, validate its ID, source, and amount and exclude it from the payout sum. The remaining net amounts must add up to the payout. |

Supported settlement currencies are USD, EUR, GBP, CAD, AUD, and JPY. For FX, provide the settlement-currency amount. Different reported currencies produce a currency mismatch. Unmapped transactions such as disputes, reserves, and transfers block publication to prevent incomplete totals. The limit is 20,000 rows and 8 MiB per side. [Stripe balance transaction fields](https://docs.stripe.com/api/balance_transactions/object)
