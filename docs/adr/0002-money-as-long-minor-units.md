# 0002: Money is a `long` in minor units plus a currency code

**Status:** Accepted, 2026-12-17

## Decision
Amounts are stored as `bigint` / Java `long` in the currency's smallest unit ($12.34 is `1234`),
always next to a 3-letter currency code. No `double`, no `float`, and no `BigDecimal` in the
ledger.

## Why
- Floating point cannot represent 0.1 exactly; sums drift by fractions of a cent.
- `BigDecimal` is exact but slow, and allows scales the currency does not have (12.345 USD).
- Integers are exact, fast, and the same in Java, SQL and JSON. This is what Stripe's API does.
- A `long` holds about 9.2 × 10^18 cents (~92 quadrillion dollars), so range is not a concern,
  but overflow is still checked (`Math.addExact`) instead of silently wrapping.

## Consequences
- Currencies with 0 decimals (JPY) or 3 decimals (KWD) still work; the API caller must know the
  exponent. Formatting for display is the client's job.
- Each currency balances separately. 100 USD of debits never offsets 100 EUR of credits.
- The database ties each posting's currency to its account's currency with a composite
  foreign key `(account_id, currency)`.
