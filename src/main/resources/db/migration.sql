CREATE TABLE IF NOT EXISTS accounts (
    id                UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    client_id         VARCHAR(128) NOT NULL,
    currency          VARCHAR(3)   NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    posted_balance    BIGINT       NOT NULL DEFAULT 0,
    pending_debit     BIGINT       NOT NULL DEFAULT 0 CHECK (pending_debit >= 0),
    pending_credit    BIGINT       NOT NULL DEFAULT 0 CHECK (pending_credit >= 0),
    status            VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE'
                      CHECK (status IN ('ACTIVE', 'CREDIT_BLOCKED', 'DEBIT_BLOCKED', 'FROZEN', 'CLOSED')),
    max_balance       BIGINT,
    min_balance       BIGINT       NOT NULL DEFAULT 0,
    allow_overdraft   BOOLEAN      NOT NULL DEFAULT false,
    overdraft_limit   BIGINT       NOT NULL DEFAULT 0 CHECK (overdraft_limit >= 0),
    version           BIGINT       NOT NULL DEFAULT 0,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_accounts_client_id ON accounts(client_id);

CREATE TABLE IF NOT EXISTS account_owners (
    account_id  UUID         NOT NULL,
    user_id     VARCHAR(128) NOT NULL,
    role        VARCHAR(16)  NOT NULL CHECK (role IN ('PRIMARY', 'SECONDARY')),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (account_id, user_id)
);

CREATE INDEX IF NOT EXISTS idx_account_owners_user_id ON account_owners(user_id);

CREATE TABLE IF NOT EXISTS transactions (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    account_id          UUID         NOT NULL,
    client_id           VARCHAR(128) NOT NULL,
    transaction_id      VARCHAR(256) NOT NULL,
    type                VARCHAR(8)   NOT NULL CHECK (type IN ('CREDIT', 'DEBIT')),
    status              VARCHAR(16)  NOT NULL DEFAULT 'COMMITTED'
                        CHECK (status IN ('PENDING', 'COMMITTED', 'VOIDED', 'EXPIRED')),
    amount              BIGINT       NOT NULL CHECK (amount > 0),
    currency            VARCHAR(3)   NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    posted_balance_after BIGINT,
    reversal_of         UUID,
    original_hold_amount BIGINT,
    expires_at          TIMESTAMPTZ,
    metadata            JSONB,
    created_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    UNIQUE(client_id, transaction_id)
);

CREATE TABLE IF NOT EXISTS idempotency_keys (
    client_id       VARCHAR(128) NOT NULL,
    transaction_id  VARCHAR(256) NOT NULL,
    request_hash    VARCHAR(64)  NOT NULL,
    response_id     UUID,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    expires_at      TIMESTAMPTZ  NOT NULL DEFAULT now() + interval '72 hours',
    PRIMARY KEY (client_id, transaction_id)
);

CREATE INDEX IF NOT EXISTS idx_idempotency_expires ON idempotency_keys(expires_at);

CREATE INDEX IF NOT EXISTS idx_txn_created_at ON transactions(account_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_txn_reversal_of ON transactions(reversal_of) WHERE reversal_of IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_txn_pending_expiry ON transactions(expires_at) WHERE status = 'PENDING' AND expires_at IS NOT NULL;

-- Prevent updates to transactions in terminal status.
-- Only PENDING transactions may be updated (to COMMITTED, VOIDED, or EXPIRED).
CREATE OR REPLACE FUNCTION prevent_terminal_txn_update() RETURNS trigger AS $$
BEGIN
    IF OLD.status IN ('COMMITTED', 'VOIDED', 'EXPIRED') THEN
        RAISE EXCEPTION 'Cannot update transaction % in terminal status %', OLD.id, OLD.status
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_prevent_terminal_txn_update ON transactions;
CREATE TRIGGER trg_prevent_terminal_txn_update
    BEFORE UPDATE ON transactions
    FOR EACH ROW
    EXECUTE FUNCTION prevent_terminal_txn_update();

-- ==========================================================================
-- ANTI-TAMPERING GUARDRAILS
-- ==========================================================================

-- 1. Append-only ledger: prevent DELETE on transactions.
--    Mistakes are corrected via reversals, never row deletion.
CREATE OR REPLACE FUNCTION prevent_txn_delete() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'DELETE on transactions table is prohibited. Use reversals instead.'
        USING ERRCODE = 'check_violation';
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_prevent_txn_delete ON transactions;
CREATE TRIGGER trg_prevent_txn_delete
    BEFORE DELETE ON transactions
    FOR EACH ROW
    EXECUTE FUNCTION prevent_txn_delete();

-- 2. Prevent DELETE on accounts.
--    Accounts are closed via status transition, never physically deleted.
CREATE OR REPLACE FUNCTION prevent_account_delete() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'DELETE on accounts table is prohibited. Close accounts via status transition.'
        USING ERRCODE = 'check_violation';
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_prevent_account_delete ON accounts;
CREATE TRIGGER trg_prevent_account_delete
    BEFORE DELETE ON accounts
    FOR EACH ROW
    EXECUTE FUNCTION prevent_account_delete();

-- 3. Currency immutability: once set, an account's currency cannot change.
--    Changing currency would corrupt all historical transaction data.
CREATE OR REPLACE FUNCTION prevent_currency_change() RETURNS trigger AS $$
BEGIN
    IF NEW.currency != OLD.currency THEN
        RAISE EXCEPTION 'Cannot change account currency after creation'
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_prevent_currency_change ON accounts;
CREATE TRIGGER trg_prevent_currency_change
    BEFORE UPDATE ON accounts
    FOR EACH ROW
    EXECUTE FUNCTION prevent_currency_change();

-- 3b. Client ID immutability: once set, an account's client_id cannot change.
--     Changing client_id would orphan the account from its original client context.
CREATE OR REPLACE FUNCTION prevent_client_id_change() RETURNS trigger AS $$
BEGIN
    IF NEW.client_id != OLD.client_id THEN
        RAISE EXCEPTION 'Cannot change account client_id after creation'
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_prevent_client_id_change ON accounts;
CREATE TRIGGER trg_prevent_client_id_change
    BEFORE UPDATE ON accounts
    FOR EACH ROW
    EXECUTE FUNCTION prevent_client_id_change();

-- 4. Version must increment by exactly 1 on each update.
--    Prevents replay attacks and ensures no updates are skipped.
CREATE OR REPLACE FUNCTION enforce_version_increment() RETURNS trigger AS $$
BEGIN
    IF NEW.version != OLD.version + 1 THEN
        RAISE EXCEPTION 'version must increment by exactly 1 (got % -> %)', OLD.version, NEW.version
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_enforce_version_increment ON accounts;
CREATE TRIGGER trg_enforce_version_increment
    BEFORE UPDATE ON accounts
    FOR EACH ROW
    EXECUTE FUNCTION enforce_version_increment();

-- 5. Transaction currency must match account currency (defense-in-depth).
--    Application layer already enforces this; trigger catches direct SQL tampering.
CREATE OR REPLACE FUNCTION enforce_txn_currency_match() RETURNS trigger AS $$
DECLARE
    acct_currency VARCHAR(3);
BEGIN
    SELECT currency INTO acct_currency FROM accounts WHERE id = NEW.account_id;
    IF acct_currency IS NULL THEN
        RAISE EXCEPTION 'Account % not found', NEW.account_id
            USING ERRCODE = 'check_violation';
    END IF;
    IF NEW.currency != acct_currency THEN
        RAISE EXCEPTION 'Transaction currency % does not match account currency %', NEW.currency, acct_currency
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_enforce_txn_currency_match ON transactions;
CREATE TRIGGER trg_enforce_txn_currency_match
    BEFORE INSERT ON transactions
    FOR EACH ROW
    EXECUTE FUNCTION enforce_txn_currency_match();

-- 6. Amount upper bound: prevent integer overflow when amounts are added to balances.
--    999,999,999,999 = ~10 billion minor units (e.g. ~$10B in cents).
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.check_constraints
        WHERE constraint_name = 'chk_txn_amount_max'
    ) THEN
        ALTER TABLE transactions ADD CONSTRAINT chk_txn_amount_max CHECK (amount <= 999999999999);
    END IF;
END $$;

-- ==========================================================================
-- SCHEMA HARDENING (defense-in-depth)
-- ==========================================================================

-- 7. Balance constraint enforcement at DB level (NFR-2.4).
--    Application WHERE clauses are the primary enforcement; these CHECKs are
--    safety nets against direct SQL manipulation or application bugs.
DO $$
BEGIN
    -- posted_balance must not exceed max_balance (when set).
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.check_constraints
        WHERE constraint_name = 'chk_acct_max_balance'
    ) THEN
        ALTER TABLE accounts ADD CONSTRAINT chk_acct_max_balance
            CHECK (max_balance IS NULL OR posted_balance <= max_balance);
    END IF;

    -- posted_balance must respect floor: min_balance (normal) or -overdraft_limit (overdraft).
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.check_constraints
        WHERE constraint_name = 'chk_acct_balance_floor'
    ) THEN
        ALTER TABLE accounts ADD CONSTRAINT chk_acct_balance_floor
            CHECK (CASE WHEN allow_overdraft THEN posted_balance >= -overdraft_limit
                        ELSE posted_balance >= min_balance END);
    END IF;

    -- min_balance must be non-negative. Negative min_balance would be a backdoor
    -- overdraft without allow_overdraft=true, bypassing overdraft_limit controls.
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.check_constraints
        WHERE constraint_name = 'chk_acct_min_balance_nonneg'
    ) THEN
        ALTER TABLE accounts ADD CONSTRAINT chk_acct_min_balance_nonneg
            CHECK (min_balance >= 0);
    END IF;

    -- overdraft_limit must be 0 when overdraft is disabled. Prevents storing a
    -- limit value that is silently ignored, reducing confusion.
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.check_constraints
        WHERE constraint_name = 'chk_acct_overdraft_consistency'
    ) THEN
        ALTER TABLE accounts ADD CONSTRAINT chk_acct_overdraft_consistency
            CHECK (allow_overdraft OR overdraft_limit = 0);
    END IF;

    -- max_balance must be >= min_balance when both are set. Contradictory constraints
    -- (e.g., max=100, min=500) would leave no valid balance, confusing operators.
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.check_constraints
        WHERE constraint_name = 'chk_acct_max_gte_min'
    ) THEN
        ALTER TABLE accounts ADD CONSTRAINT chk_acct_max_gte_min
            CHECK (max_balance IS NULL OR max_balance >= min_balance);
    END IF;

    -- posted_balance upper bound: ~$10 trillion in cents. Prevents accumulation
    -- toward BIGINT max over millions of credits.
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.check_constraints
        WHERE constraint_name = 'chk_acct_balance_upper_bound'
    ) THEN
        ALTER TABLE accounts ADD CONSTRAINT chk_acct_balance_upper_bound
            CHECK (posted_balance <= 999999999999999);
    END IF;
END $$;

-- 8. Exactly one PRIMARY owner per account.
--    Application logic creates a PRIMARY at account creation and blocks adding
--    another, but a concurrent INSERT or direct SQL could violate this.
CREATE UNIQUE INDEX IF NOT EXISTS idx_one_primary_per_account
    ON account_owners(account_id) WHERE role = 'PRIMARY';

-- 9. Max 2 secondary owners per account.
--    Application checks countSecondaryOwners before INSERT, but a concurrent
--    INSERT can race past that check. This trigger serializes the check.
CREATE OR REPLACE FUNCTION enforce_max_secondary_owners() RETURNS trigger AS $$
DECLARE
    cnt INTEGER;
BEGIN
    IF NEW.role = 'SECONDARY' THEN
        PERFORM pg_advisory_xact_lock(hashtext(NEW.account_id::text));
        SELECT COUNT(*) INTO cnt FROM account_owners
        WHERE account_id = NEW.account_id AND role = 'SECONDARY';
        IF cnt >= 2 THEN
            RAISE EXCEPTION 'Account % already has the maximum of 2 secondary owners', NEW.account_id
                USING ERRCODE = 'check_violation';
        END IF;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_enforce_max_secondary_owners ON account_owners;
CREATE TRIGGER trg_enforce_max_secondary_owners
    BEFORE INSERT ON account_owners
    FOR EACH ROW
    EXECUTE FUNCTION enforce_max_secondary_owners();

-- 9b. Prevent UPDATE on account_owners.
--     Role is immutable. Owners are added (INSERT) or removed (DELETE), never modified.
--     Without this, UPDATE role='SECONDARY' WHERE role='PRIMARY' would leave 0 primaries.
CREATE OR REPLACE FUNCTION prevent_owner_update() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'UPDATE on account_owners is prohibited. Remove and re-add owners instead.'
        USING ERRCODE = 'check_violation';
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_prevent_owner_update ON account_owners;
CREATE TRIGGER trg_prevent_owner_update
    BEFORE UPDATE ON account_owners
    FOR EACH ROW
    EXECUTE FUNCTION prevent_owner_update();

-- 10. Transaction column immutability.
--     When a PENDING transaction is updated (to COMMITTED/VOIDED/EXPIRED), only
--     status, amount, posted_balance_after, and updated_at may change. All other
--     columns are immutable once inserted to preserve ledger integrity.
CREATE OR REPLACE FUNCTION restrict_txn_update_columns() RETURNS trigger AS $$
BEGIN
    IF NEW.account_id != OLD.account_id
       OR NEW.client_id != OLD.client_id
       OR NEW.transaction_id != OLD.transaction_id
       OR NEW.type != OLD.type
       OR NEW.currency != OLD.currency
       OR NEW.reversal_of IS DISTINCT FROM OLD.reversal_of
       OR NEW.original_hold_amount IS DISTINCT FROM OLD.original_hold_amount
       OR NEW.expires_at IS DISTINCT FROM OLD.expires_at
       OR NEW.metadata IS DISTINCT FROM OLD.metadata
       OR NEW.created_at != OLD.created_at THEN
        RAISE EXCEPTION 'Cannot modify immutable columns on transaction %', OLD.id
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_restrict_txn_update_columns ON transactions;
CREATE TRIGGER trg_restrict_txn_update_columns
    BEFORE UPDATE ON transactions
    FOR EACH ROW
    EXECUTE FUNCTION restrict_txn_update_columns();

-- 11. original_hold_amount must be positive when set.
--     A zero or negative hold amount is nonsensical.
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.check_constraints
        WHERE constraint_name = 'chk_txn_hold_amount_positive'
    ) THEN
        ALTER TABLE transactions ADD CONSTRAINT chk_txn_hold_amount_positive
            CHECK (original_hold_amount IS NULL OR original_hold_amount > 0);
    END IF;
END $$;

-- 12. COMMITTED transactions must have posted_balance_after (audit trail).
--     PENDING/VOIDED/EXPIRED must NOT have it (funds haven't moved or were released).
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.check_constraints
        WHERE constraint_name = 'chk_txn_balance_after_presence'
    ) THEN
        ALTER TABLE transactions ADD CONSTRAINT chk_txn_balance_after_presence
            CHECK (
                (status = 'COMMITTED' AND posted_balance_after IS NOT NULL)
                OR (status IN ('PENDING', 'VOIDED', 'EXPIRED') AND posted_balance_after IS NULL)
            );
    END IF;
END $$;

-- 13. Reversal chain guard: cannot reverse a reversal.
--     Application blocks this, but direct SQL INSERT could create a chain
--     (A reverses B which reverses C), making the audit trail unresolvable.
CREATE OR REPLACE FUNCTION prevent_reversal_chain() RETURNS trigger AS $$
DECLARE
    parent_reversal_of UUID;
BEGIN
    IF NEW.reversal_of IS NOT NULL THEN
        SELECT reversal_of INTO parent_reversal_of
        FROM transactions WHERE id = NEW.reversal_of;
        IF parent_reversal_of IS NOT NULL THEN
            RAISE EXCEPTION 'Cannot reverse transaction % which is itself a reversal', NEW.reversal_of
                USING ERRCODE = 'check_violation';
        END IF;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_prevent_reversal_chain ON transactions;
CREATE TRIGGER trg_prevent_reversal_chain
    BEFORE INSERT ON transactions
    FOR EACH ROW
    EXECUTE FUNCTION prevent_reversal_chain();

-- 15. expires_at only valid on hold transactions.
--     A direct credit/debit with expires_at is nonsensical.
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.check_constraints
        WHERE constraint_name = 'chk_txn_expires_at_holds_only'
    ) THEN
        ALTER TABLE transactions ADD CONSTRAINT chk_txn_expires_at_holds_only
            CHECK (expires_at IS NULL OR original_hold_amount IS NOT NULL);
    END IF;
END $$;

-- 16. reversal_of only valid on COMMITTED transactions.
--     A PENDING reversal is not a valid concept — reversals settle immediately.
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.check_constraints
        WHERE constraint_name = 'chk_txn_reversal_committed_only'
    ) THEN
        ALTER TABLE transactions ADD CONSTRAINT chk_txn_reversal_committed_only
            CHECK (reversal_of IS NULL OR status = 'COMMITTED');
    END IF;
END $$;

-- ==========================================================================
-- PARTITIONING (future — when transactions table exceeds ~10M rows)
-- ==========================================================================
-- Strategy: RANGE partition by created_at (monthly).
-- Migration path:
--   1. CREATE TABLE transactions_partitioned (LIKE transactions INCLUDING ALL)
--      PARTITION BY RANGE (created_at);
--   2. CREATE partitions for each month:
--      CREATE TABLE transactions_y2026m03 PARTITION OF transactions_partitioned
--      FOR VALUES FROM ('2026-03-01') TO ('2026-04-01');
--   3. Backfill from transactions → transactions_partitioned.
--   4. Rename tables (swap) in a single transaction.
--   5. Set up monthly cron to create future partitions.
-- Benefits: instant DROP PARTITION for retention vs expensive DELETE + VACUUM.
-- Note: idx_txn_created_at on (account_id, created_at DESC) includes created_at
-- but leads with account_id. Partitioned table may need a separate index on
-- (created_at) alone for partition pruning on time-range-only queries.
