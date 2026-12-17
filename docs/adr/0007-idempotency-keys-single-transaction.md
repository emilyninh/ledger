# 0007: HTTP Idempotency-Key, stored in the same transaction as the work

**Status:** Accepted, 2026-12-17

## Context
A client sends `POST /v1/transfers`, the connection drops, and it can't tell whether the
transfer happened. It must be able to retry safely. ADR 0005's `UNIQUE(source)` doesn't help:
every call to `transfer()` creates a new transfer id, so a retry looks like a brand-new event.

## Decision
`POST /v1/transfers` requires an `Idempotency-Key` header (missing → 400). `IdempotencyService`:

```
BEGIN
  INSERT INTO idempotency_keys (key, request_hash, 'IN_PROGRESS') ON CONFLICT DO NOTHING
    inserted → do the transfer → UPDATE key SET DONE, response → COMMIT
    exists   → hash differs → 422 idempotency_key_invalid
               DONE         → return the stored status + body, header Idempotent-Replayed: true
```

- `request_hash` = SHA-256 of `POST /v1/transfers` + the request body (parsed, re-serialized),
  so the same key can't be reused for a different request or endpoint.
- **Everything is one transaction.** No other transaction can ever see `IN_PROGRESS`:
  a concurrent duplicate blocks on the uncommitted unique-key row, then sees `DONE`.
  Verified: 50 simultaneous requests with one key → exactly one transfer.

## Trade-offs
- **Failures are not cached.** If the transfer throws (insufficient funds), the transaction
  rolls back, including the key, so a retry is evaluated again. Stripe caches 4xx results;
  we chose the simpler behavior, which is safe because a failed request moved no money.
- **Only works when all side effects are in this database.** Week 2's call to the card
  processor can't be rolled back. That flow will commit `IN_PROGRESS` first, call out, then
  record the result in a second transaction, with `IN_PROGRESS` → 409 for concurrent retries.
- **Keys are global**, not per client, because there's no authentication yet. With merchants
  it becomes `PRIMARY KEY (merchant_id, key)`.
- Keys are never deleted yet. An expiry job (e.g. after 24h) uses `idempotency_keys_created_idx`.
