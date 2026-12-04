# ADR 1 · Remote statements, SQL, and execution boundaries

**English** · [简体中文](0001-reconciliation.zh-CN.md)

**Status** Accepted

When both statements are in PostgreSQL, a FULL JOIN performs most of the matching in one query. For remote statements, the application handles HTTP waits, Retry-After, and statement completeness. The project benchmarks both paths and measures import, query, and network costs within their respective scopes. The SQL experiment uses the v1 settlement calendar and compares every result. [Measured SQL baseline](../performance.md)

Each inbox directory binds both statements to a hash and coverage cutoff. Scheduling independent batches keeps transaction versions and duplicates together. The per-side limit is 20,000 rows and 8 MiB. All three execution strategies share matching rules. Each process has its own in-flight limit, so a multi-instance deployment needs a shared capacity budget for the database and bank.

A short transaction claims the job with an expiring token. Bank requests run outside the database transaction, leaving the connection pool available for queries and writes. On completion, a transaction checks ownership and publishes results. Recovery can reread a statement and still commit one run because the unique key and transaction protect the final result. [Recovery checks](../acceptance.md)

The operator workbench and JSON API use the same Spring Boot authentication, paging, and queries. Server-rendered forms use CSRF protection. The Stripe test key belongs to the upstream importer process.
