-- Development seed data for local testing.
-- Mounted as /docker-entrypoint-initdb.d/02-seed.sql in docker-compose.
-- All amounts are in minor currency units (cents). 10000 = $100.00.

-- ============================================================
-- Account 1: Active USD, balance $100.00, max_balance $1000.00
-- Has credit + debit history, one reversal, and metadata usage.
-- ============================================================
INSERT INTO accounts (id, client_id, currency, posted_balance, status, max_balance, min_balance, allow_overdraft, overdraft_limit)
VALUES ('a0000000-0000-0000-0000-000000000001', 'demo-client', 'USD', 10000, 'ACTIVE', 100000, 0, false, 0);

INSERT INTO account_owners (account_id, user_id, role)
VALUES ('a0000000-0000-0000-0000-000000000001', 'user-alice', 'PRIMARY');

-- Seed credit: +$200.00
INSERT INTO transactions (id, account_id, client_id, transaction_id, type, status, amount, currency, posted_balance_after, metadata)
VALUES ('t0000000-0000-0000-0000-000000000001', 'a0000000-0000-0000-0000-000000000001',
        'demo-client', 'seed-credit-1', 'CREDIT', 'COMMITTED', 20000, 'USD', 20000,
        '{"source": "bank_transfer", "reference": "BT-001"}');

-- Debit: -$50.00
INSERT INTO transactions (id, account_id, client_id, transaction_id, type, status, amount, currency, posted_balance_after, metadata)
VALUES ('t0000000-0000-0000-0000-000000000002', 'a0000000-0000-0000-0000-000000000001',
        'demo-client', 'seed-debit-1', 'DEBIT', 'COMMITTED', 5000, 'USD', 15000,
        '{"purpose": "subscription", "merchant": "Netflix"}');

-- Partial reversal of the debit: +$50.00 reversed (credit-back)
INSERT INTO transactions (id, account_id, client_id, transaction_id, type, status, amount, currency, posted_balance_after, reversal_of)
VALUES ('t0000000-0000-0000-0000-000000000003', 'a0000000-0000-0000-0000-000000000001',
        'demo-client', 'seed-reversal-1', 'CREDIT', 'COMMITTED', 5000, 'USD', 20000,
        't0000000-0000-0000-0000-000000000002');

-- Another debit: -$100.00 (balance now $100.00 = 10000 cents, matches posted_balance)
INSERT INTO transactions (id, account_id, client_id, transaction_id, type, status, amount, currency, posted_balance_after)
VALUES ('t0000000-0000-0000-0000-000000000004', 'a0000000-0000-0000-0000-000000000001',
        'demo-client', 'seed-debit-2', 'DEBIT', 'COMMITTED', 10000, 'USD', 10000);

-- ============================================================
-- Account 2: Active EUR, overdraft enabled, balance €50.00
-- Has 1 primary + 2 secondary owners (at max).
-- Has an active PENDING debit hold of €30.00.
-- ============================================================
INSERT INTO accounts (id, client_id, currency, posted_balance, pending_debit, status, min_balance, allow_overdraft, overdraft_limit)
VALUES ('a0000000-0000-0000-0000-000000000002', 'demo-client', 'EUR', 5000, 3000, 'ACTIVE', 0, true, 20000);

INSERT INTO account_owners (account_id, user_id, role)
VALUES ('a0000000-0000-0000-0000-000000000002', 'user-alice', 'PRIMARY'),
       ('a0000000-0000-0000-0000-000000000002', 'user-bob', 'SECONDARY'),
       ('a0000000-0000-0000-0000-000000000002', 'user-charlie', 'SECONDARY');

-- Initial credit: +€50.00
INSERT INTO transactions (id, account_id, client_id, transaction_id, type, status, amount, currency, posted_balance_after)
VALUES ('t0000000-0000-0000-0000-000000000010', 'a0000000-0000-0000-0000-000000000002',
        'demo-client', 'seed-eur-credit-1', 'CREDIT', 'COMMITTED', 5000, 'EUR', 5000);

-- Active debit hold: €30.00 (PENDING — can be committed or voided via API)
INSERT INTO transactions (id, account_id, client_id, transaction_id, type, status, amount, currency, original_hold_amount, expires_at)
VALUES ('t0000000-0000-0000-0000-000000000011', 'a0000000-0000-0000-0000-000000000002',
        'demo-client', 'seed-eur-hold-1', 'DEBIT', 'PENDING', 3000, 'EUR', 3000,
        now() + interval '24 hours');

-- ============================================================
-- Account 3: Credit-blocked USD, balance $75.00, min_balance $10.00
-- Can debit but not credit. Useful for testing status enforcement.
-- ============================================================
INSERT INTO accounts (id, client_id, currency, posted_balance, status, min_balance)
VALUES ('a0000000-0000-0000-0000-000000000003', 'demo-client', 'USD', 7500, 'CREDIT_BLOCKED', 1000);

INSERT INTO account_owners (account_id, user_id, role)
VALUES ('a0000000-0000-0000-0000-000000000003', 'user-bob', 'PRIMARY');

INSERT INTO transactions (id, account_id, client_id, transaction_id, type, status, amount, currency, posted_balance_after)
VALUES ('t0000000-0000-0000-0000-000000000020', 'a0000000-0000-0000-0000-000000000003',
        'demo-client', 'seed-usd3-credit-1', 'CREDIT', 'COMMITTED', 7500, 'USD', 7500);

-- ============================================================
-- Account 4: Debit-blocked USD, balance $25.00
-- Can credit but not debit. Useful for testing status enforcement.
-- ============================================================
INSERT INTO accounts (id, client_id, currency, posted_balance, status)
VALUES ('a0000000-0000-0000-0000-000000000004', 'demo-client', 'USD', 2500, 'DEBIT_BLOCKED');

INSERT INTO account_owners (account_id, user_id, role)
VALUES ('a0000000-0000-0000-0000-000000000004', 'user-charlie', 'PRIMARY');

INSERT INTO transactions (id, account_id, client_id, transaction_id, type, status, amount, currency, posted_balance_after)
VALUES ('t0000000-0000-0000-0000-000000000030', 'a0000000-0000-0000-0000-000000000004',
        'demo-client', 'seed-usd4-credit-1', 'CREDIT', 'COMMITTED', 2500, 'USD', 2500);

-- ============================================================
-- Account 5: Frozen USD, balance $0.00
-- Cannot credit or debit. Has history showing how it reached zero.
-- ============================================================
INSERT INTO accounts (id, client_id, currency, posted_balance, status)
VALUES ('a0000000-0000-0000-0000-000000000005', 'demo-client', 'USD', 0, 'FROZEN');

INSERT INTO account_owners (account_id, user_id, role)
VALUES ('a0000000-0000-0000-0000-000000000005', 'user-alice', 'PRIMARY');

-- Was credited $50.00, then debited $50.00, then frozen
INSERT INTO transactions (id, account_id, client_id, transaction_id, type, status, amount, currency, posted_balance_after)
VALUES ('t0000000-0000-0000-0000-000000000040', 'a0000000-0000-0000-0000-000000000005',
        'demo-client', 'seed-usd5-credit-1', 'CREDIT', 'COMMITTED', 5000, 'USD', 5000);

INSERT INTO transactions (id, account_id, client_id, transaction_id, type, status, amount, currency, posted_balance_after)
VALUES ('t0000000-0000-0000-0000-000000000041', 'a0000000-0000-0000-0000-000000000005',
        'demo-client', 'seed-usd5-debit-1', 'DEBIT', 'COMMITTED', 5000, 'USD', 0);

-- ============================================================
-- Account 6: Closed USD, balance $0.00
-- Terminal state. No operations allowed.
-- ============================================================
INSERT INTO accounts (id, client_id, currency, posted_balance, status)
VALUES ('a0000000-0000-0000-0000-000000000006', 'demo-client', 'USD', 0, 'CLOSED');

INSERT INTO account_owners (account_id, user_id, role)
VALUES ('a0000000-0000-0000-0000-000000000006', 'user-bob', 'PRIMARY');

-- ============================================================
-- Verification: balance invariant must hold for all seeded accounts.
-- SUM(committed credits) - SUM(committed debits) = posted_balance
--
-- Account 1: 20000 - 5000 + 5000 - 10000 = 10000 ✓
-- Account 2: 5000 (hold is PENDING, not counted) = 5000 ✓
-- Account 3: 7500 = 7500 ✓
-- Account 4: 2500 = 2500 ✓
-- Account 5: 5000 - 5000 = 0 ✓
-- Account 6: 0 (no transactions) = 0 ✓
-- ============================================================
