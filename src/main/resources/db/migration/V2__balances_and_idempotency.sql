-- =====================================================================
-- V2: cached balances, overdraft rule, idempotency keys.
-- (V1 is already released, so it is never edited. Changes go in new versions.)
-- =====================================================================

-- ---------------------------------------------------------------------
-- Cached balance on the account row (ADR 0006).
--
-- Postings stay the source of truth. This column is a running total that
-- LedgerService updates in the SAME transaction as the postings, so:
--   * a balance read is one row, not a SUM over every posting ever, and
--   * the account row is the natural thing to lock (SELECT ... FOR UPDATE).
-- LedgerRepository.findBalanceDrift() proves cache = SUM(postings).
-- ---------------------------------------------------------------------
ALTER TABLE ledger_accounts
    ADD COLUMN debits_minus_credits bigint  NOT NULL DEFAULT 0,
    ADD COLUMN version              bigint  NOT NULL DEFAULT 0,      -- +1 per change; for the optimistic-locking benchmark
    ADD COLUMN overdraft_allowed    boolean NOT NULL DEFAULT false;

-- Backfill from existing postings.
UPDATE ledger_accounts a
SET debits_minus_credits = COALESCE((
    SELECT SUM(CASE WHEN p.direction = 'DEBIT' THEN p.amount ELSE -p.amount END)
    FROM ledger_postings p
    WHERE p.account_id = a.account_id), 0);

-- No-negative-balance rule, as the last line of defense behind the Java check.
-- "Negative" is relative to the account's normal side:
--   ASSET/EXPENSE (debit-normal):     debits - credits must be >= 0
--   LIABILITY/REVENUE (credit-normal): debits - credits must be <= 0
ALTER TABLE ledger_accounts ADD CONSTRAINT ledger_accounts_no_overdraft CHECK (
    overdraft_allowed
    OR CASE WHEN kind IN ('ASSET', 'EXPENSE') THEN debits_minus_credits >= 0
            ELSE debits_minus_credits <= 0
       END
);

-- ---------------------------------------------------------------------
-- HTTP Idempotency-Key storage (ADR 0007).
-- ---------------------------------------------------------------------
CREATE TABLE idempotency_keys (
    idempotency_key text        PRIMARY KEY CHECK (length(idempotency_key) BETWEEN 1 AND 255),
    request_hash    text        NOT NULL,           -- SHA-256 of method + path + body
    status          text        NOT NULL CHECK (status IN ('IN_PROGRESS', 'DONE')),
    response_status int,
    response_body   text,
    created_at      timestamptz NOT NULL DEFAULT now(),
    completed_at    timestamptz,

    CHECK ((status = 'DONE') = (response_status IS NOT NULL))
);

-- For the future expiry job ("delete keys older than 24h").
CREATE INDEX idempotency_keys_created_idx ON idempotency_keys (created_at);
