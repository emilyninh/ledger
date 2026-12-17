# ledge

A double-entry payment ledger in the style of Stripe's internal ledger: every movement of money is
an append-only, balanced journal entry, and the books provably balance.

**Status:** week 1 of 4. Ledger core + transfers under concurrency done. Next: payments state machine,
load-test numbers. See [`docs/adr`](docs/adr) for the design decisions.

## The rules

1. **Every journal entry balances.** Per currency, total debits = total credits.
   Enforced by the Java domain *and* by a Postgres constraint trigger at commit ([ADR 0004](docs/adr/0004-invariants-enforced-in-the-database.md)).
2. **History is never edited.** Postings and entries are append-only; UPDATE, DELETE and TRUNCATE are rejected by the database.
   Corrections are reversal entries.
3. **Money is an integer.** `long` minor units + currency code ([ADR 0002](docs/adr/0002-money-as-long-minor-units.md)).
4. **Posting a business event twice is a no-op.** `UNIQUE(source_type, source_id)` ([ADR 0005](docs/adr/0005-idempotent-posting-by-source.md)).
5. **No overdrafts, even under concurrency.** Accounts are locked in id order (`SELECT … FOR UPDATE`) before the funds check;
   a DB `CHECK` is the backstop ([ADR 0006](docs/adr/0006-pessimistic-locking-and-cached-balances.md)).
6. **Retries are safe.** `POST /v1/transfers` requires an `Idempotency-Key`; same key → same response, money moves once
   ([ADR 0007](docs/adr/0007-idempotency-keys-single-transaction.md)).

## Example: a $100 charge with a $3 fee

```
POST /v1/ledger/journal-entries
{
  "source_type": "payment_capture",
  "source_id":   "pay_789",
  "postings": [
    { "account_id": "<card_receivable>", "direction": "DEBIT",  "amount": 10000, "currency": "USD" },
    { "account_id": "<merchant_payable>", "direction": "CREDIT", "amount":  9700, "currency": "USD" },
    { "account_id": "<fee_revenue>",      "direction": "CREDIT", "amount":   300, "currency": "USD" }
  ]
}
→ 201 { "entry_id": "…", "replayed": false }     (same request again → 200, "replayed": true)
```

| Endpoint | |
|---|---|
| `POST /v1/ledger/accounts` | `{owner_type, owner_id, name, kind: ASSET\|LIABILITY\|REVENUE\|EXPENSE, currency}` |
| `GET /v1/ledger/accounts/{id}` | Account plus balance, signed by its normal side |
| `POST /v1/ledger/journal-entries` | 201 new · 200 replay · 409 same source, different postings · 422 unbalanced / insufficient funds |
| `POST /v1/transfers` | Header `Idempotency-Key` (required). `{from_account_id, to_account_id, amount, currency}` → 201; replay → same response + `Idempotent-Replayed: true`; 422 insufficient funds / key reused with a different body |

## Run it

Needs Java 21 and Docker (Docker Desktop, Colima, or OrbStack).

```bash
./mvnw verify                  # all tests, incl. Postgres via Testcontainers
./mvnw spring-boot:test-run    # run the app on :8080 against a throwaway Postgres container

# or against a persistent local Postgres:
docker compose up -d && ./mvnw spring-boot:run
```

## Tests

| Suite | What it proves |
|---|---|
| `JournalEntryTest` | Unbalanced, single-posting, zero/negative, mixed-currency, overflow entries are rejected |
| `JournalEntryPropertiesTest` | jqwik, 1,000 random cases per property: every balanced entry is accepted; changing any one amount or direction is rejected; the whole ledger always sums to 0 |
| `LedgerServiceIntegrationTest` | The design doc's charge → settle → refund → payout example ends with the right balances; replay and conflict behavior |
| `LedgerDatabaseGuardsIntegrationTest` | Raw SQL that bypasses Java still cannot update/delete postings, commit an unbalanced entry, or mismatch currencies |
| `LedgerApiIntegrationTest` | HTTP status codes and JSON shape |
| `TransferConcurrencyIntegrationTest` | 1,000 concurrent 3¢ withdrawals from a 1,000¢ wallet: exactly 333 succeed, balance 1. 1,000 opposite-direction transfers: no deadlocks. Money conserved across a ring of wallets. Cached balances never drift |
| `TransferIdempotencyIntegrationTest` | 50 simultaneous retries with one key → one transfer; key reuse with a different body → 422; failed requests don't burn the key |

## Stack
Java 21 · Spring Boot 3.5 · Postgres 16 · Flyway · plain SQL via `JdbcClient` · JUnit 5 · jqwik · Testcontainers
