# Study guide 1: the ledger core

Goal: by the end you can explain every line of the ledger core with this file closed,
and answer the "check yourself" questions out loud.

## Reading order (data model first, not controller first)

| # | File | What to look for | Time |
|---|---|---|---|
| 1 | `src/main/resources/db/migration/V1__ledger_core.sql` | The 3 tables, and the 5 rules in the header comment. Find the line that enforces each rule. | 25m |
| 2 | `domain/Direction.java`, `AccountKind.java` | Why a liability's balance is `-(debits − credits)` | 10m |
| 3 | `domain/PostingLine.java`, `JournalEntry.java` | Where the "must balance" check lives; why `Math::addExact` | 15m |
| 4 | `LedgerService.post` | The 3 outcomes: new, replay, conflict | 15m |
| 5 | `LedgerRepository` | Every SQL statement; `ON CONFLICT DO NOTHING` | 15m |
| 6 | `api/LedgerController`, `ApiExceptionHandler` | How exceptions become 404/409/422 | 10m |
| 7 | Tests, in this order: `JournalEntryTest` → `JournalEntryPropertiesTest` → `LedgerDatabaseGuardsIntegrationTest` → `LedgerServiceIntegrationTest` | What each test would catch if someone broke the code | 30m |
| 8 | `docs/adr/0001`…`0005` | Could you defend each decision to a skeptical interviewer? | 20m |

## Trace: posting the $100 capture

```
POST /v1/ledger/journal-entries  {source: payment_capture/pay_789, 3 postings}
│
├─ LedgerController.post
│    builds PostingLine × 3        ← amount > 0? currency "USD" valid?
│    builds JournalEntry           ← ≥ 2 lines? USD: +10000 −9700 −300 = 0 ✓
│
└─ LedgerService.post   ─── @Transactional: BEGIN ───────────────────────────────┐
     requireAccountsMatch          SELECT * FROM ledger_accounts WHERE id IN (…)   │
                                   all 3 exist? all USD? ✓                         │
     insertEntryIfAbsent           INSERT journal_entries … ON CONFLICT DO NOTHING │
        │                                                                          │
        ├─ 1 row inserted ──► insertPostings: INSERT ledger_postings × 3           │
        │                     return (entry_id, replayed=false) → HTTP 201         │
        │                                                                          │
        └─ 0 rows (already posted) ──► load existing postings, compare as a bag    │
                 same  → (old entry_id, replayed=true)  → HTTP 200                 │
                 diff  → DuplicateSourceConflictException → HTTP 409               │
                                                                                   │
   COMMIT ◄────────────────────────────────────────────────────────────────────────┘
     └─ Postgres runs the DEFERRED trigger ledger_check_entry_balanced
        for each new row: ≥ 2 postings? per currency debits = credits?
        ✗ → whole transaction rolls back (Java bug can't corrupt the ledger)
```

Balances after the design doc's full example (capture → settle → refund $25 → payout $72):

```
account            kind       debits   credits   balance (normal side)
card_receivable    ASSET      10000    10000        0
merchant payable   LIABILITY   9700     9700        0
cash               ASSET      10000     9700      300
fee_revenue        REVENUE        0      300      300   ← cash kept = fees earned
```

## Check yourself (answer out loud before opening)

<details><summary>1. Why can't the balance check be a normal (non-deferred) trigger?</summary>
An entry is several INSERTs. After the first posting it's unbalanced by design. An immediate
check would reject every entry. Deferred = check at COMMIT, when all postings are in.
</details>

<details><summary>2. The Java constructor already rejects unbalanced entries. Why also check in the DB?</summary>
Java isn't the only writer: future services, migrations, someone in psql during an incident.
The DB is the last line of defense, and the guard tests prove it with raw SQL. (ADR 0004)
</details>

<details><summary>3. What goes wrong with "SELECT by source; if missing, INSERT"?</summary>
Race: two retries both see "missing", both insert → double-posted money (or, with the UNIQUE
constraint, a 500 error instead of a clean replay). ON CONFLICT DO NOTHING makes the second
transaction wait for the first and then do nothing.
</details>

<details><summary>4. A retry arrives with the same source_id but amount 999 instead of 100. What happens, and why not just return the old entry?</summary>
409 conflict. Same key + different body means the caller has a bug; returning the old entry
would hide it. Stripe does the same with Idempotency-Key mismatches.
</details>

<details><summary>5. Why is the merchant payable balance shown as +500, not −500?</summary>
It's a LIABILITY, credit-normal. Raw debits−credits = −500; `AccountKind.balanceFrom` flips the
sign so humans see "we owe them 500".
</details>

<details><summary>6. You posted a capture with the wrong amount. How do you fix it?</summary>
You can't UPDATE. Post a reversal entry (`JournalEntry.reversal`) that undoes it, then post the
correct entry. History shows both: the auditor can see what happened and when.
</details>

<details><summary>7. What would `JournalEntryPropertiesTest.changingAnySingleAmountMakesItRejected` catch that the example tests don't?</summary>
Any bug where some specific combination of amounts/accounts slips through, e.g. a check that
only compares the first debit with the first credit. jqwik tries 1,000 random shapes (1-10 debits,
1-10 credits, repeated accounts) and shrinks any failure to a minimal example.
</details>

<details><summary>8. Why 100 USD debit + 100 EUR credit is rejected even though 100 = 100.</summary>
Balance is per currency. Moving value between currencies is an FX trade that needs its own
accounts (USD side and EUR side each balance).
</details>

## Interview sound bite (practice saying it in under 60 seconds)

> "The ledger is double-entry and append-only. Every business event becomes one journal entry,
> keyed by its source so retries are no-ops. Each entry's postings must balance per currency.
> I enforce that twice: in the domain constructor, and in Postgres with a deferred constraint
> trigger that runs at commit, so even raw SQL can't commit an unbalanced entry or edit history.
> Amounts are longs in minor units with an explicit DEBIT/CREDIT direction. I chose direction over
> signed amounts to make sign bugs impossible to write silently. Property tests generate a
> thousand random entries per rule to try to break it."
