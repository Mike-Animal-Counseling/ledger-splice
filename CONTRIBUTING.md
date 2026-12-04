# Contributing to LedgerSplice

**English** · [简体中文](CONTRIBUTING.zh-CN.md)

Use repository Issues for ordinary bugs and feature requests. For reconciliation bugs, include the commit, JDK version, the smallest synthetic statement that reproduces the issue, and the expected and observed classification or difference. [Security reporting](SECURITY.md)

Create a branch from `main`. For rule changes, include a transaction that distinguishes the previous and new behavior, and check that replay is idempotent. For concurrency changes, report the same dataset, in-flight limit, and environment for both measurements. [Experimental methods](docs/load-study.md)

Run the same checks as CI from the repository root. The Java integration tests use Docker. The Stripe adapter tests use local samples.

```sh
./mvnw verify
python3 -m unittest discover -s adapters/stripe/tests
python3 benchmarks/test_mock_bank.py
```

Open a PR against `main` with the issue, the change in behavior, and the checks you ran. Use synthetic data in examples and logs, and remove credentials and real transactions.
