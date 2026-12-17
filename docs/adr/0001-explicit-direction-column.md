# 0001: Explicit DEBIT/CREDIT direction with positive amounts

**Status:** Accepted, 2026-12-17

## Context
A posting needs to say which side of the ledger it is on. There are two common encodings:

1. A `direction` column (`DEBIT` / `CREDIT`) plus an amount that is always positive.
2. A signed amount (debit `+`, credit `-`), where an entry balances when `SUM(amount) = 0`.

## Decision
Use an explicit `direction` column with positive amounts (`CHECK (amount > 0)`).

## Why
Explicit direction makes the accounting intent self-documenting in queries and in schema
constraints. It prevents accidental sign-flip bugs when summing or aggregating balances:
with signed amounts, a missing minus sign in one code path silently produces a wrong
balance that still "looks like" a number. With a direction column, a posting can never
have an ambiguous sign, and `amount > 0` is enforceable by the database.

## Consequences
- Balance queries must translate direction into a sign:
  `SUM(CASE WHEN direction = 'DEBIT' THEN amount ELSE -amount END)`.
  This happens in exactly two places (`LedgerRepository.debitsMinusCredits`, the DB balance
  trigger), and both are tested.
- Inside the Java domain, `PostingLine.signedAmount()` does the same conversion for
  validation. The signed form is a calculation detail; it is never stored.
- The "human" balance of an account depends on its kind (assets are debit-normal,
  liabilities credit-normal); see `AccountKind.balanceFrom`.
