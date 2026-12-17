# 0006: Pessimistic row locks in account-id order, with a cached balance on the account row

**Status:** Accepted, 2026-12-17

## Context
Transfers must never overdraw a wallet, even with many concurrent requests on the same account.
The classic bug is check-then-act: two transactions both read balance 5, both decide "5 ≥ 3, OK",
both write, and the wallet ends at −1.

## Decision
1. **Cached balance.** `ledger_accounts.debits_minus_credits` is a running total, updated in the
   same transaction as the postings. Postings remain the source of truth;
   `findBalanceDrift()` proves cache = `SUM(postings)`.
2. **Lock before check.** `LedgerService.post` starts with
   `SELECT … WHERE account_id IN (…) ORDER BY account_id FOR UPDATE`. The overdraft check then
   reads a balance no one else can change until we commit.
3. **Global lock order.** Always lock accounts sorted by `account_id`. A cycle of waits
   (deadlock) needs two transactions taking locks in opposite orders, so it can't happen.
   Overall order for every write path: idempotency key → accounts → journal entry.
4. **The DB CHECK is the final guard.** `ledger_accounts_no_overdraft` rejects a negative
   balance on non-overdraft accounts, whatever Java does.
5. **Overdraft is an account property** (`overdraft_allowed`, default false), and the rule
   applies to *every* journal entry, not just transfers.

## Verified
`TransferConcurrencyIntegrationTest`: 1,000 virtual threads take 3¢ each from a 1,000¢ wallet.
Exactly 333 succeed, final balance is 1, no drift. A mutation test (removing `FOR UPDATE`) made it fail:
stale reads pass the Java check and the DB CHECK rejects them as 500 errors instead of clean 422s.

## Alternatives considered
- **No cache; `SUM(postings)` per check.** Correct, but O(postings) per transfer, and there's no
  single row to lock, so it needs SERIALIZABLE or advisory locks.
- **SERIALIZABLE isolation.** Correct without explicit locks, but conflicts surface as
  serialization failures that every caller must retry.
- **Optimistic locking** (`UPDATE … WHERE version = :seen`, retry on 0 rows). No waiting, but
  under heavy contention on one hot account most attempts fail and retry. **Benchmarked against
  this design in week 3.** The `version` column is already in place for it.
- **Atomic conditional update** (`UPDATE … SET bal = bal - :x WHERE bal >= :x`). Great for one
  account; awkward for multi-account entries with per-account rules.

## Consequences
- Throughput on a single hot account is bounded by one transaction at a time on that row.
  That's the "hot account" problem, measured and addressed in week 3.
- Any future write path must go through `LedgerService.post` or the drift audit will flag it.
