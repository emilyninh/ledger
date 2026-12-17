# 0003: Plain SQL (`JdbcClient`) instead of JPA/Hibernate

**Status:** Accepted, 2026-12-17

## Decision
Use Spring's `JdbcClient` with hand-written SQL. No JPA entities.

## Why
- The ledger's correctness depends on exact SQL: `INSERT ... ON CONFLICT DO NOTHING`,
  `SELECT ... FOR UPDATE` in a fixed lock order (week 2), deferred constraint triggers.
  JPA hides or fights all of these.
- Postings are append-only. JPA's dirty checking and `merge` are designed for mutable rows;
  here they are only a way to issue an accidental UPDATE.
- Every query is visible in one class (`LedgerRepository`), which is easier to review,
  to explain in an interview, and to `EXPLAIN ANALYZE` during load testing.

## Consequences
- Row mapping is manual (a few lines per type).
- Schema changes go through Flyway migrations only.
