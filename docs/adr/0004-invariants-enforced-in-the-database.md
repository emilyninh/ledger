# 0004: Ledger invariants are enforced in the database, not only in Java

**Status:** Accepted, 2026-12-17

## Context
The core rule is: every journal entry balances, and postings are never changed.
The Java domain already refuses to build an unbalanced `JournalEntry`. But Java is not the
only writer a database ever has: a future service, a migration script, or a person in `psql`
during an incident can all write rows.

## Decision
Defense in depth. The same rules are enforced twice:

| Rule | Java | Postgres |
|---|---|---|
| Entry balances per currency | `JournalEntry` constructor | Deferred constraint trigger, checked at COMMIT |
| At least 2 postings | `JournalEntry` constructor | Same trigger (also fires on the entry row) |
| Amount > 0 | `PostingLine` constructor | `CHECK (amount > 0)` |
| Posting currency = account currency | `LedgerService.requireAccountsMatch` | Composite FK `(account_id, currency)` |
| Append-only | No update/delete methods exist | `BEFORE UPDATE OR DELETE` / `TRUNCATE` triggers raise |

## Why a *deferred* trigger
An entry is written as several INSERTs. After the first posting it is, correctly, unbalanced.
`DEFERRABLE INITIALLY DEFERRED` postpones the check until COMMIT, when all postings of the
transaction are present. If any entry is unbalanced the whole transaction rolls back.

## Consequences
- Every posting insert costs one extra query at commit (sum of that entry's postings, using
  `ledger_postings_entry_idx`). Measured in week 3's load test.
- Tests cannot clean up with DELETE/TRUNCATE; each test creates its own accounts instead.
- Corrections are made the accounting way: post a *reversal* entry, never edit history.
