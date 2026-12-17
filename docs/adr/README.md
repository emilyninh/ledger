# Architecture Decision Records

| # | Decision | Status |
|---|---|---|
| [0001](0001-explicit-direction-column.md) | Explicit DEBIT/CREDIT direction with positive amounts | Accepted |
| [0002](0002-money-as-long-minor-units.md) | Money is a `long` in minor units plus a currency code | Accepted |
| [0003](0003-plain-sql-over-jpa.md) | Plain SQL (`JdbcClient`) instead of JPA/Hibernate | Accepted |
| [0004](0004-invariants-enforced-in-the-database.md) | Ledger invariants are enforced in the database, not only in Java | Accepted |
| [0005](0005-idempotent-posting-by-source.md) | One journal entry per business event, via `UNIQUE(source_type, source_id)` | Accepted |
| [0006](0006-pessimistic-locking-and-cached-balances.md) | Pessimistic row locks in account-id order, cached balance on the account row | Accepted |
| [0007](0007-idempotency-keys-single-transaction.md) | HTTP `Idempotency-Key`, stored in the same transaction as the work | Accepted |
