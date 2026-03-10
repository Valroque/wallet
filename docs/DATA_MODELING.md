# Data Modeling — Best Practices for Financial Ledger Systems

Compiled from TigerBeetle, Stripe, Modern Treasury, Square/Block, pgledger, and PostgreSQL community sources.

---

## 1. Schema Design Patterns

### The Three-Object Model (Industry Consensus)
Every major implementation converges on: **Accounts**, **Transactions** (journal entries), **Entries** (debit/credit legs). TigerBeetle stores cumulative `debits_posted`, `credits_posted`, `debits_pending`, `credits_pending` on accounts rather than a single signed balance — avoids sign-confusion and makes reconciliation trivial.

### Our Design Decision
We use **single-entry with metadata** — each transaction is a single credit or debit against one account, not double-entry. This avoids hot-account contention at scale (the "omnibus clearing account" problem in double-entry systems). Accounting views can be derived from the transaction log.

**Trade-off**: No built-in guarantee that "money in = money out" across the system. Reconciliation (P2.2) becomes more important.

---

## 2. Constraint Enforcement Strategy

| Layer | Use For | Our Implementation |
|---|---|---|
| **CHECK constraints** | Single-row validation (`amount > 0`, `status IN (...)`, `min_balance >= 0`, balance ceiling/floor) | 10 CHECKs across accounts + transactions |
| **Triggers** | Cross-row/cross-table invariants (terminal immutability, column immutability, reversal chain guard, max owners, currency match) | 8 triggers |
| **Application** | Complex business logic (status transitions, hold lifecycle, reversal amount tracking) | WalletService |

**Key rule**: Push constraints as close to the database as possible. Application logic is the primary enforcement; DB constraints are the safety net. Never rely solely on application-level validation for financial invariants.

**Trigger race condition caveat**: Triggers using `SELECT COUNT(*)` or `SELECT ... INTO` at READ COMMITTED isolation are vulnerable to TOCTOU races under concurrent INSERTs. Fix with advisory locks (`pg_advisory_xact_lock`) or SERIALIZABLE isolation.

---

## 3. Indexing Strategy

### Core Principles
- **Partial indexes** for subset queries: `WHERE status = 'PENDING' AND expires_at IS NOT NULL` keeps the index small.
- **Composite indexes** for ordered queries: `(account_id, created_at DESC)` for transaction history.
- **No over-indexing** on write-heavy tables — each index adds write overhead.
- **FK columns must be indexed** if using FKs (PostgreSQL does NOT auto-index FK columns). We dropped FKs so this doesn't apply, but the triggers doing lookups still benefit from indexes on `account_id`, `reversal_of`.
- **Partial indexes on NULLable FK-like columns**: `WHERE reversal_of IS NOT NULL` avoids indexing the majority of rows where the column is NULL.

---

## 4. Foreign Keys: Our No-FK Design

**Why we dropped FKs**: Each FK is maintained by an invisible system trigger. 5 FKs degrade UPDATE performance ~28.5%. For a ledger targeting 10k TPS, this overhead is significant.

**How we compensate**:
- `trg_enforce_txn_currency_match` does a SELECT lookup to verify account exists on INSERT.
- `trg_prevent_reversal_chain` verifies the referenced transaction on INSERT.
- Application logic always operates within UnitOfWork transactions.
- Future: reconciliation job to detect orphaned records.

**When to re-add FKs**: If throughput requirements relax below ~1,000 writes/sec, FKs add safety with negligible cost.

---

## 5. Immutability

### Our Implementation
- **Transactions in terminal status** (COMMITTED, VOIDED, EXPIRED): `trg_prevent_terminal_txn_update` blocks all UPDATEs.
- **Transactions in PENDING status**: `trg_restrict_txn_update_columns` allows only `status`, `amount`, `posted_balance_after`, `updated_at` to change.
- **Transaction DELETEs**: `trg_prevent_txn_delete` blocks unconditionally.
- **Account DELETEs**: `trg_prevent_account_delete` blocks unconditionally.
- **Currency immutability**: `trg_prevent_currency_change` on accounts.
- **Corrections**: Via reversal entries, never by modifying existing rows.

---

## 6. Idempotency Key Design

### Our Implementation
`UNIQUE(client_id, transaction_id)` on the transactions table. Client-scoped — different clients can use the same `transaction_id` independently.

### Gaps vs Industry Best Practice (Brandur/Stripe pattern)
- **Stored request params** (resolved): We now store a SHA-256 hash of normalized request parameters in the `idempotency_keys` table. Retries with different parameters but the same idempotency key are rejected with 422 (`IDEMPOTENCY_MISMATCH`).
- **Key expiry** (resolved): Idempotency keys now have a 72-hour TTL (`expires_at` column, default `now() + interval '72 hours'`). A background reaper (`IdempotencyService.reapExpired`) deletes expired keys in batches.
- **No recovery points**: Our idempotency is all-or-nothing (DB transaction). Brandur's pattern tracks partial completion for multi-step operations.
- **No locking on the key**: Concurrent retries both hit the DB; one wins, the other falls back to `handleIdempotency`. This works but relies on the UNIQUE constraint race.

The remaining gaps (recovery points, key locking) are acceptable trade-offs for our current scope.

---

## 7. Balance Computation

### Our Approach
**Stored balances updated atomically with transaction inserts**, inside the same DB transaction. Three stored columns: `posted_balance`, `pending_debit`, `pending_credit`. One computed: `available_balance = posted_balance - pending_debit`.

### Reconciliation Invariant
`SUM(committed credits) - SUM(committed debits) = posted_balance` — asserted in integration tests after every mutating test.

### vs TigerBeetle
TigerBeetle stores four cumulative counters (`debits_posted`, `credits_posted`, `debits_pending`, `credits_pending`). We store the net balance instead of cumulative counters. Both approaches work; cumulative counters make reconciliation more explicit.

---

## 8. Temporal Data

**Always TIMESTAMPTZ** — we use this correctly everywhere. PostgreSQL stores a UTC instant internally; display is session-timezone-aware.

**Anti-patterns we avoid**: No `timestamp without time zone` anywhere. No reliance on server timezone.

---

## 9. Money Storage

**BIGINT in smallest currency unit** (cents, paise, etc.). Never float/double. We enforce this with an ArchUnit rule that fails the build if `float` or `double` appears anywhere in the codebase.

**Multi-currency**: Each account has a fixed `currency` column (immutable via trigger). Transactions must match (`trg_enforce_txn_currency_match`). No cross-currency arithmetic.

**Amount bounds**: `CHECK (amount > 0)` and `CHECK (amount <= 999_999_999_999)` prevent zero, negative, and overflow-risk amounts.

---

## 10. Concurrency Control

### Our Approach: Optimistic Locking via Version + Atomic WHERE Clauses

- `version BIGINT` on accounts, enforced to increment by exactly 1 (`trg_enforce_version_increment`).
- Balance mutations use `UPDATE ... WHERE id = $1 AND currency = $2 AND status IN (...) AND balance_check ... RETURNING *`. If no row returned, the operation failed (insufficient funds, wrong currency, wrong status).
- No explicit `SELECT FOR UPDATE` — the UPDATE itself is atomic.

### Trade-off
Under extreme contention on a single account (~100+ writes/sec), retries will increase. Modern Treasury's insight: at that point, consider **balance locking** (validate resulting balance meets conditions) rather than version-based checking. Our atomic WHERE approach already does this implicitly.

### Advisory Lock Gap
The `trg_enforce_max_secondary_owners` trigger has a TOCTOU race at READ COMMITTED. Two concurrent INSERTs can both pass the COUNT check. Fix: add `pg_advisory_xact_lock` in the trigger.

---

## 11. Partitioning

**Not needed yet.** Partition transaction tables when they exceed tens of millions of rows. Strategy: range by month on `created_at`. Benefits: instant `DROP PARTITION` for retention vs. expensive `DELETE` + `VACUUM`.

**Preparation**: Our `idx_txn_created_at ON (account_id, created_at DESC)` is already partition-friendly since `created_at` would be the partition key.

---

## 12. Account Lifecycle

**Status enum** (`ACTIVE`, `CREDIT_BLOCKED`, `DEBIT_BLOCKED`, `FROZEN`, `CLOSED`) — not soft deletes. Closed accounts remain queryable. No `deleted_at` column.

---

## 13. JSONB Metadata

**Used correctly**: `metadata JSONB` on transactions for caller-provided context (merchant info, reference IDs, etc.). All critical fields are proper columns. No amounts or balances in JSONB.

**Missing**: No GIN or expression index on metadata. If metadata queries become a hot path, add `CREATE INDEX ... USING gin(metadata jsonb_path_ops)` or expression indexes on known keys.

---

## 14. Schema Versioning

**Current**: Single `migration.sql` with idempotent DDL (`CREATE ... IF NOT EXISTS`, `DO $$ ... IF NOT EXISTS ... $$`). Forward-only.

**Future**: When schema changes require data migration, use expand-contract pattern: add new column → backfill → update code → drop old column.

---

## References

- [TigerBeetle Data Modeling](https://docs.tigerbeetle.com/coding/data-modeling/)
- [Square Books Blog Post](https://developer.squareup.com/blog/books-an-immutable-double-entry-accounting-database-service/)
- [Modern Treasury: How to Scale a Ledger (4-part series)](https://www.moderntreasury.com/journal/how-to-scale-a-ledger-part-i)
- [Stripe Ledger Blog](https://stripe.com/blog/ledger-stripe-system-for-tracking-and-validating-money-movement)
- [Brandur: Idempotency Keys in Postgres](https://brandur.org/idempotency-keys)
- [pgledger Implementation](https://www.pgrs.net/2025/03/24/pgledger-ledger-implementation-in-postgresql/)
- [PostgreSQL Don't Do This (Wiki)](https://wiki.postgresql.org/wiki/Don't_Do_This)
- [Crunchy Data: Working with Money in Postgres](https://www.crunchydata.com/blog/working-with-money-in-postgres)
- [Modern Treasury: Designing Ledgers with Optimistic Locking](https://www.moderntreasury.com/journal/designing-ledgers-with-optimistic-locking)
