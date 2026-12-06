# LedgerSplice

**English** · [简体中文](README.zh-CN.md)

LedgerSplice is a Java service that reconciles payment ledgers against bank settlement statements. It discovers sealed batches, records transaction-level differences, and lets operators review evidence and export CSV reports. PostgreSQL stores the original inputs, results, and retry state.

## Quick start

Run from the repository root with Docker Compose v2, a POSIX shell, and OpenSSL.

```sh
./ledger demo
```

Open the [demo workbench](http://127.0.0.1:8090), sign in as `operator` with `OPERATOR_PASSWORD` from `.local/demo.env`, and select `demo-v1` to inspect the bundled synthetic results. The workbench opens in English and remembers your language selection.

For daily intake, run `./ledger daily` and open the [daily workbench](http://127.0.0.1:8091). Use the password in `.local/daily.env` and deliver sealed batches to `inbox/<datasetId>/`. [Intake and operations](docs/operations.md)

## Architecture

![Sealed files and Stripe payouts enter the inbox. LedgerSplice reconciles each batch, stores results in PostgreSQL, and serves the workbench, API, and CSV reports.](docs/figures/architecture.svg)

LedgerSplice runs on Spring Boot and supports bounded virtual-thread workers. [System design and recovery](docs/architecture.md)

## Documentation

- [Operations](docs/operations.md) covers the file contract, bank gateway, retries, HTTP endpoints, and backups.
- [Stripe Sandbox](docs/stripe-sandbox.md) covers the bundled example and connecting a test account.
- [Acceptance](docs/acceptance.md) covers end-to-end checks and reproduction.
- [Performance](docs/load-study.md) covers load curves, concurrency comparisons, and JFR recordings.

## Build and test

Run `./mvnw verify` with JDK 21+, Docker, and Python 3.11+. GitHub Actions runs the suite on Java 21 and 25. The application image uses Java 25. [CI](https://github.com/Mike-Animal-Counseling/ledger-splice/actions/workflows/verify.yml) · [Contributing](CONTRIBUTING.md)

## License and security

LedgerSplice is available under the [MIT License](LICENSE). The Maven Wrapper retains its [Apache License 2.0](licenses/maven-wrapper-LICENSE.txt) and [third-party notices](licenses/maven-wrapper-NOTICE.txt). [Security reporting](SECURITY.md)
