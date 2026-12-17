# Study guide 2: transfers, concurrency, idempotency keys

Goal: explain, without notes, why 1,000 concurrent withdrawals can't overdraw a wallet,
why there are no deadlocks, and why a retried request can't move money twice.

## Reading order

| # | File | What to look for | Time |
|---|---|---|---|
| 1 | `db/migration/V2__balances_and_idempotency.sql` | The 3 new account columns, the `no_overdraft` CHECK, the `idempotency_keys` table. Why V2, not an edit to V1? | 20m |
| 2 | `LedgerRepository.lockAccounts`, `applyDelta`, `findBalanceDrift` | `ORDER BY … FOR UPDATE`; read the Javadoc on lock order | 15m |
| 3 | `LedgerService.post` | The 4 numbered steps. Why is step 3 *after* step 2? | 20m |
| 4 | `transfer/TransferService` | How "from/to" becomes DEBIT/CREDIT; why mixed kinds are rejected | 10m |
| 5 | `idempotency/IdempotencyService`, `IdempotencyRepository`, `transfer/TransferController` | Where the transaction starts; what is hashed | 20m |
| 6 | `TransferConcurrencyIntegrationTest`, `TransferIdempotencyIntegrationTest` | The start gate; what each assertion proves | 25m |
| 7 | `docs/adr/0006`, `0007` | Alternatives considered: could you argue for one of them? | 15m |

## Trace 1: the race that the lock prevents

Wallet W holds 5¢. Two requests each want 3¢.

```
WITHOUT the lock (the bug)                 WITH  SELECT … FOR UPDATE
T1: read W = 5                             T1: lock W, read 5
T2: read W = 5                             T2: lock W …… waits for T1
T1: 5 - 3 ≥ 0 ✓  write W = 2               T1: 5 - 3 ≥ 0 ✓  write 2, COMMIT  → lock released
T2: 5 - 3 ≥ 0 ✓  write W = -1  ✗           T2: … granted, reads 2 (latest committed!)
                                               2 - 3 < 0 → InsufficientFunds → 422
```

We actually tried the left column (mutation test: comment out `FOR UPDATE`). The Java check was
fooled, and the **DB CHECK constraint** caught every overdraft, but as 500 errors instead of clean
422s. So the lock buys correct *behavior*, and the CHECK is a backstop.

## Trace 2: why sorted locking prevents deadlocks

```
Lock "from" first (bad)               Lock in account_id order (what we do), say A < B
T1 (A→B): lock A ✓                     T1 (A→B): lock A ✓, lock B ✓ … commit
T2 (B→A): lock B ✓                     T2 (B→A): lock A … waits (doesn't hold B yet!)
T1: lock B … waits for T2                        … T1 commits → T2 gets A, then B ✓
T2: lock A … waits for T1   💥 deadlock
```

Postgres would detect the left case after ~1s and abort one transaction. Sorted order makes the
cycle impossible. The whole system's lock order is: **idempotency key → accounts → journal entry**.

## Trace 3: `POST /v1/transfers` with `Idempotency-Key: k1`, sent twice at once

```
          request #1                                   request #2
BEGIN                                        BEGIN
INSERT k1 IN_PROGRESS ✓ (row uncommitted)    INSERT k1 … ON CONFLICT → waits on #1's row
lock wallets, post entry, move balances              │
UPDATE k1 = DONE, body = {...}                       │
COMMIT ─────────────────────────────────────────────►│ conflict resolved: inserted 0 rows
→ 201 {id: t_1}                              SELECT k1 → DONE, same hash → stored body
                                             COMMIT → 201 {id: t_1}, Idempotent-Replayed: true
```

## Check yourself (out loud first)

<details><summary>1. Postings are the source of truth. Why add a cached balance at all?</summary>
Speed (one row instead of SUM over all history) and, more importantly, a single row to lock.
Without it there's nothing to SELECT … FOR UPDATE, and you'd need SERIALIZABLE isolation or advisory locks.
The drift audit proves the cache matches the postings.
</details>

<details><summary>2. Under READ COMMITTED, T2 waited for T1's lock. Does T2 see the old balance (5) or the new one (2)?</summary>
The new one. When a FOR UPDATE lock is granted after waiting, Postgres re-reads the latest committed version
of the row. That's why "lock, then read, then check" works without SERIALIZABLE.
</details>

<details><summary>3. Why is the overdraft check after `insertEntryIfAbsent`, not before?</summary>
A replay must return the original result. If a payout drained an account to 0 and the caller retries the same
payout, checking funds first would wrongly say "insufficient funds" instead of "already done".
(Test: `replayIsNotBlockedByABalanceThatChangedSinceTheOriginalPost`.)
</details>

<details><summary>4. What's the difference between ADR 0005 (source uniqueness) and ADR 0007 (Idempotency-Key)?</summary>
0005: the *ledger* never records the same business event twice; the caller names the event.
0007: the *API client* can retry an HTTP request and get the same response. A transfer gets a fresh id
on each call, so without the key a retry would be a new event.
</details>

<details><summary>5. Same key, different amount. Why 422 instead of just running the new request?</summary>
Same key means "this is a retry of the same thing". A different body is a client bug (key reuse),
and silently doing either the old or the new request would hide it.
</details>

<details><summary>6. A transfer fails with insufficient funds. The client retries with the same key after a top-up. What happens? Is that what Stripe does?</summary>
It succeeds: the failure rolled back the key too, so nothing was cached. Stripe caches 4xx responses
instead. Ours is simpler and safe because the failed request moved no money (ADR 0007).
</details>

<details><summary>7. Why can't this single-transaction idempotency design work for charging a card (week 2)?</summary>
The card network call is outside our database. If we crash after the bank charges but before COMMIT,
the rollback erases our key but not the charge. A retry would charge again. Week 2 needs IN_PROGRESS
committed *before* the external call, plus recovery for unknown outcomes.
</details>

<details><summary>8. Name two alternatives to pessimistic locking and when you'd pick them.</summary>
Optimistic (version column + retry): low contention, no lock waits; it falls over on a hot account.
SERIALIZABLE: no explicit locks to get wrong, but every caller must retry serialization failures.
Week 3 benchmarks optimistic against pessimistic.
</details>

<details><summary>9. The concurrency test uses 1,000 threads but Hikari has 10 connections. Is it still a real race?</summary>
Yes. Up to 10 transactions run truly at once on the same wallet row, which is all a race needs. The other
990 queue for a connection. The start gate makes sure they all start together instead of trickling in.
</details>

## Sound bite (under 60 seconds)

> "Transfers lock the involved account rows with SELECT FOR UPDATE, always in account-id order so
> there can't be deadlocks, then check funds against the locked balance. That balance is a cached
> running total on the account row, updated in the same transaction as the postings, and a drift audit
> proves it equals the sum of postings. A CHECK constraint is the backstop: when I removed the lock in a
> mutation test, the Java check was fooled by stale reads and the database caught every overdraft.
> My concurrency test fires 1,000 withdrawals of 3 cents at a 1,000-cent wallet. Exactly 333 succeed.
> Retries are safe through an Idempotency-Key stored in the same transaction as the transfer, so
> 50 simultaneous retries produce exactly one transfer."
