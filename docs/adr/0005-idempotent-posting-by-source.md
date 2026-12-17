# 0005: One journal entry per business event, via `UNIQUE(source_type, source_id)`

**Status:** Accepted, 2026-12-17

## Context
The payment flow will call the ledger after a capture, refund or payout. Those callers retry
(network errors, crashes, Kafka redelivery). A retried "post the capture" must not move the
money twice.

## Decision
Every journal entry names the business event that caused it: `(source_type, source_id)`,
for example `("payment_capture", "pay_789")`. That pair is `UNIQUE`. Posting uses
`INSERT ... ON CONFLICT (source_type, source_id) DO NOTHING`:

- Inserted a row: write the postings, return `replayed = false` (HTTP 201).
- Row already existed, same postings (in any order): return the original entry, `replayed = true`
  (HTTP 200). Nothing is written.
- Row already existed, *different* postings: `DuplicateSourceConflictException` (HTTP 409).
  A retry must be identical. Silently returning the old entry would hide a caller bug.

## Why ON CONFLICT instead of "SELECT, then INSERT if missing"
Check-then-insert has a race: two concurrent requests both see "missing" and both insert.
With ON CONFLICT, Postgres makes the second transaction wait on the first one's uncommitted
row; when the first commits, the second does nothing. (A concurrency test for this arrives in
week 2, along with API-level `Idempotency-Key` headers, which solve a different problem:
replaying the *HTTP response*.)
