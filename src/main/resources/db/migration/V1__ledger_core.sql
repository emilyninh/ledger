-- =====================================================================
-- Ledger core: accounts, journal entries, postings.
--
-- Rules this schema enforces by itself, even if the Java code has a bug
-- or someone runs SQL by hand (see docs/adr/0004):
--   1. Postings are append-only. No UPDATE, no DELETE.
--   2. Every journal entry balances: per currency, total DEBIT = total CREDIT.
--   3. A posting's currency matches its account's currency.
--   4. Amounts are positive integers in minor units (cents).
--   5. One journal entry per business event (source_type, source_id).
-- =====================================================================

CREATE TABLE ledger_accounts (
    account_id  uuid        PRIMARY KEY,
    owner_type  text        NOT NULL,            -- 'PLATFORM', 'MERCHANT', ...
    owner_id    text        NOT NULL,            -- e.g. merchant id
    name        text        NOT NULL,            -- e.g. 'payable', 'cash', 'fee_revenue'
    kind        text        NOT NULL CHECK (kind IN ('ASSET', 'LIABILITY', 'REVENUE', 'EXPENSE')),
    currency    char(3)     NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    created_at  timestamptz NOT NULL DEFAULT now(),

    UNIQUE (owner_type, owner_id, name, currency),
    -- Target of the composite foreign key below (rule 3).
    UNIQUE (account_id, currency)
);

CREATE TABLE journal_entries (
    entry_id    uuid        PRIMARY KEY,
    source_type text        NOT NULL,            -- 'payment_capture', 'refund', 'manual', ...
    source_id   text        NOT NULL,            -- id of the business event
    description text,
    created_at  timestamptz NOT NULL DEFAULT now(),

    -- Rule 5: posting the same business event twice is a no-op, not a double charge.
    UNIQUE (source_type, source_id)
);

CREATE TABLE ledger_postings (
    posting_id  bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    entry_id    uuid        NOT NULL REFERENCES journal_entries (entry_id),
    account_id  uuid        NOT NULL,
    direction   text        NOT NULL CHECK (direction IN ('DEBIT', 'CREDIT')),
    amount      bigint      NOT NULL CHECK (amount > 0),          -- rule 4
    currency    char(3)     NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),

    -- Rule 3: (account_id, currency) must match a real account row.
    FOREIGN KEY (account_id, currency) REFERENCES ledger_accounts (account_id, currency)
);

-- Balance reads scan one account's postings; entry checks scan one entry's postings.
CREATE INDEX ledger_postings_account_idx ON ledger_postings (account_id);
CREATE INDEX ledger_postings_entry_idx   ON ledger_postings (entry_id);

-- ---------------------------------------------------------------------
-- Rule 1: append-only.
-- ---------------------------------------------------------------------
CREATE FUNCTION ledger_reject_mutation() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'ledger table % is append-only: % is not allowed', TG_TABLE_NAME, TG_OP
        USING ERRCODE = 'restrict_violation';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER ledger_postings_append_only
    BEFORE UPDATE OR DELETE ON ledger_postings
    FOR EACH ROW EXECUTE FUNCTION ledger_reject_mutation();
CREATE TRIGGER ledger_postings_no_truncate
    BEFORE TRUNCATE ON ledger_postings
    FOR EACH STATEMENT EXECUTE FUNCTION ledger_reject_mutation();

CREATE TRIGGER journal_entries_append_only
    BEFORE UPDATE OR DELETE ON journal_entries
    FOR EACH ROW EXECUTE FUNCTION ledger_reject_mutation();
CREATE TRIGGER journal_entries_no_truncate
    BEFORE TRUNCATE ON journal_entries
    FOR EACH STATEMENT EXECUTE FUNCTION ledger_reject_mutation();

-- ---------------------------------------------------------------------
-- Rule 2: every entry balances.
--
-- A balanced entry is several INSERTs, and halfway through it is
-- (correctly) unbalanced. So the check is DEFERRED: it runs at COMMIT,
-- after all postings of the transaction are in. If any entry touched by
-- the transaction is unbalanced, the whole transaction rolls back.
-- ---------------------------------------------------------------------
CREATE FUNCTION ledger_check_entry_balanced() RETURNS trigger AS $$
DECLARE
    posting_count int;
    bad_currency  text;
BEGIN
    SELECT count(*) INTO posting_count
    FROM ledger_postings WHERE entry_id = NEW.entry_id;

    IF posting_count < 2 THEN
        RAISE EXCEPTION 'journal entry % is unbalanced: it has % posting(s), needs at least 2',
            NEW.entry_id, posting_count
            USING ERRCODE = 'check_violation';
    END IF;

    SELECT currency INTO bad_currency
    FROM ledger_postings
    WHERE entry_id = NEW.entry_id
    GROUP BY currency
    HAVING sum(CASE WHEN direction = 'DEBIT' THEN amount ELSE 0 END)
        <> sum(CASE WHEN direction = 'CREDIT' THEN amount ELSE 0 END)
    LIMIT 1;

    IF bad_currency IS NOT NULL THEN
        RAISE EXCEPTION 'journal entry % is unbalanced in %: debits <> credits',
            NEW.entry_id, bad_currency
            USING ERRCODE = 'check_violation';
    END IF;

    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

-- Catches an entry inserted with no (or one) posting.
CREATE CONSTRAINT TRIGGER journal_entries_balanced
    AFTER INSERT ON journal_entries
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION ledger_check_entry_balanced();

-- Catches postings that unbalance an entry, including postings added to
-- an entry that was committed earlier.
CREATE CONSTRAINT TRIGGER ledger_postings_balanced
    AFTER INSERT ON ledger_postings
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION ledger_check_entry_balanced();
