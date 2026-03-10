# Wallet Service — Requirements

## Overview
A lightweight, high-performance wallet service that manages accounts, balances, and transactions. Designed to be self-hosted and used by client systems (payment platforms, marketplaces, fintech apps) that need reliable money management for their users.

---

## Functional Requirements

### FR-1: Accounts
- **FR-1.1**: A client can create accounts for its users.
- **FR-1.2**: Each account holds a single currency (e.g., USD, INR, EUR). Currency is set at creation and cannot be changed.
- **FR-1.3**: Balances are stored as integers in the smallest currency unit (cents, paise, etc.) — no decimals.
- **FR-1.4**: Each account has a status that governs what operations are allowed (see FR-3).
- **FR-1.5**: A client can retrieve an account by ID, including its current balance breakdown, status, and owners.

### FR-2: Account Ownership
- **FR-2.1**: Each account has exactly one **primary owner** (`user_id` from the client's system).
- **FR-2.2**: Each account may have up to two **secondary owners**.
- **FR-2.3**: Owners are associated at account creation or added/removed later via API.
- **FR-2.4**: Owner role is either `PRIMARY` or `SECONDARY`. There must always be exactly one primary owner.
- **FR-2.5**: A single user can own multiple accounts (e.g., one USD account and one INR account).
- **FR-2.6**: Ownership information is returned when retrieving an account.

### FR-3: Account Status & Lifecycle
- **FR-3.1**: An account can be in one of the following statuses:
  | Status | Credits | Debits | Holds | Description |
  |---|---|---|---|---|
  | `ACTIVE` | Yes | Yes | Yes | Normal operating state |
  | `CREDIT_BLOCKED` | No | Yes | Debit only | Only debits/debit-holds allowed |
  | `DEBIT_BLOCKED` | Yes | No | Credit only | Only credits/credit-holds allowed |
  | `FROZEN` | No | No | No | All operations blocked, reversible |
  | `CLOSED` | No | No | No | Terminal state, cannot be reopened |
- **FR-3.2**: Valid status transitions:
  - `ACTIVE` → `CREDIT_BLOCKED`, `DEBIT_BLOCKED`, `FROZEN`, `CLOSED`
  - `CREDIT_BLOCKED` → `ACTIVE`, `FROZEN`, `CLOSED`
  - `DEBIT_BLOCKED` → `ACTIVE`, `FROZEN`, `CLOSED`
  - `FROZEN` → `ACTIVE`, `CLOSED`
  - `CLOSED` → *(no transitions, terminal)*
- **FR-3.3**: Closing an account with a non-zero posted balance or any active holds must be rejected.
- **FR-3.4**: Credit/debit/hold operations must check account status before proceeding and return a clear error if blocked.
- **FR-3.5**: Voiding an active hold is always allowed regardless of account status (you must be able to release holds on a frozen account).
- **FR-3.6**: Committing an active hold follows the same status rules as a direct credit/debit.

### FR-4: Multi-Balance Model
- **FR-4.1**: Each account maintains three balance views:
  | Balance | Definition | Meaning |
  |---|---|---|
  | `posted_balance` | Sum of all committed (settled) transactions | Actual settled funds in the account |
  | `pending_debit` | Sum of all active (uncommitted) debit holds | Money reserved but not yet taken |
  | `pending_credit` | Sum of all active (uncommitted) credit holds | Money incoming but not yet settled |
  | `available_balance` | `posted_balance - pending_debit` | What the account can actually spend right now |
- **FR-4.2**: `available_balance` is computed, not stored. It is derived on read as `posted_balance - pending_debit`.
- **FR-4.3**: Direct credits and debits (non-hold) modify `posted_balance` immediately.
- **FR-4.4**: Debit sufficiency checks use `available_balance`, not `posted_balance`. This means that outstanding holds reduce what you can spend even before they settle.
- **FR-4.5**: When the account is returned via GET, all four balance values are included in the response.

#### Example: Multi-Balance in Action

> **Scenario**: User has $100.00 (10000 cents) in their account. A hotel places a $30.00 hold, then the user tries to spend $80.00.
>
> **Initial state:**
> ```
> posted_balance:    10000
> pending_debit:         0
> pending_credit:        0
> available_balance: 10000
> ```
>
> **After hotel hold of 3000:**
> ```
> posted_balance:    10000   ← unchanged, money not taken yet
> pending_debit:      3000   ← hotel hold reserved
> pending_credit:        0
> available_balance:  7000   ← 10000 - 3000
> ```
>
> **User tries to spend 8000:** REJECTED — available_balance (7000) < 8000
>
> **User spends 5000 instead:** Succeeds (direct debit, modifies posted_balance)
> ```
> posted_balance:     5000   ← 10000 - 5000
> pending_debit:      3000   ← hotel hold still active
> pending_credit:        0
> available_balance:  2000   ← 5000 - 3000
> ```
>
> **Hotel commits the hold for 2500 (partial capture):**
> ```
> posted_balance:     2500   ← 5000 - 2500
> pending_debit:         0   ← hold fully released (even though only 2500 captured)
> pending_credit:        0
> available_balance:  2500   ← 2500 - 0
> ```

### FR-5: Transactions (Credit & Debit)
- **FR-5.1**: A client can credit (add money to) an account. This increases `posted_balance` immediately.
- **FR-5.2**: A client can debit (remove money from) an account. This decreases `posted_balance` immediately.
- **FR-5.3**: Each transaction has an amount (positive integer), currency, and optional metadata (JSON).
- **FR-5.4**: Transaction currency must match the account currency.
- **FR-5.5**: Debits must fail atomically if the account has insufficient available balance (no overdraft, unless configured — see FR-8).
- **FR-5.6**: Each committed transaction records the `posted_balance_after` for auditability.
- **FR-5.7**: A client can list transactions for an account with pagination (limit/offset).

### FR-6: Inflight / Hold Transactions (Two-Phase)
- **FR-6.1**: A client can place a **hold** on an account, reserving funds without moving them.
- **FR-6.2**: A hold transaction has a status lifecycle:
  ```
  PENDING  ──→  COMMITTED   (funds move, hold released)
           ──→  VOIDED      (hold released, no funds move)
           ──→  EXPIRED     (hold released automatically after expiry)
  ```
- **FR-6.3**: **Debit hold** — reserves funds for a future debit:
  - Increases `pending_debit` by the hold amount.
  - Decreases `available_balance` (but `posted_balance` is unchanged).
  - Fails if `available_balance < hold amount`.
- **FR-6.4**: **Credit hold** — signals an incoming credit not yet settled:
  - Increases `pending_credit` by the hold amount.
  - `posted_balance` and `available_balance` are unchanged (incoming money is not spendable until committed).
- **FR-6.5**: **Commit** — settles a pending hold:
  - The commit amount can be **less than or equal to** the original hold amount (partial capture).
  - The commit amount **cannot exceed** the original hold amount.
  - For debit holds: decreases `posted_balance` by the commit amount, decreases `pending_debit` by the **full original hold amount** (releases the entire reservation).
  - For credit holds: increases `posted_balance` by the commit amount, decreases `pending_credit` by the **full original hold amount**.
  - Records `posted_balance_after` on the transaction.
- **FR-6.6**: **Void** — cancels a pending hold without moving funds:
  - For debit holds: decreases `pending_debit` by the hold amount.
  - For credit holds: decreases `pending_credit` by the hold amount.
  - No change to `posted_balance`.
- **FR-6.7**: **Expiry** — holds have an optional `expires_at` timestamp:
  - If set, the hold is automatically voided when it expires.
  - If not set, the hold remains pending indefinitely until explicitly committed or voided.
  - Expired holds are treated identically to voided holds.
- **FR-6.8**: Only holds in `PENDING` status can be committed or voided. Attempting to commit/void a hold that is already `COMMITTED`, `VOIDED`, or `EXPIRED` returns an error.
- **FR-6.9**: Hold operations (create, commit, void) are idempotent using the same `(client_id, transaction_id)` mechanism.

#### Example: Debit Hold (Card Auth/Capture)

> **Scenario**: E-commerce order. Authorize $50 at checkout, capture $45 at shipment (item was $5 cheaper than estimated).
>
> **Step 1 — Place hold:**
> ```
> POST /accounts/{id}/hold
> {
>   "client_id": "ecommerce-svc",
>   "transaction_id": "order-7890-auth",
>   "type": "DEBIT",
>   "amount": 5000,
>   "currency": "USD"
> }
> → 201: transaction with status=PENDING
> → pending_debit increases by 5000, available_balance decreases by 5000
> ```
>
> **Step 2 — Commit (partial capture):**
> ```
> POST /transactions/{txn_id}/commit
> {
>   "amount": 4500
> }
> → 200: transaction with status=COMMITTED
> → posted_balance decreases by 4500
> → pending_debit decreases by 5000 (full hold released)
> → net effect: user "gets back" 500 of the original reservation
> ```

#### Example: Credit Hold (ACH Deposit)

> **Scenario**: User deposits $200 via ACH. Bank confirms initiation but funds take 2 days to settle.
>
> **Step 1 — Place credit hold:**
> ```
> POST /accounts/{id}/hold
> {
>   "client_id": "banking-svc",
>   "transaction_id": "ach-deposit-1234",
>   "type": "CREDIT",
>   "amount": 20000,
>   "currency": "USD",
>   "expires_at": "2026-03-12T00:00:00Z"
> }
> → 201: transaction with status=PENDING
> → pending_credit increases by 20000
> → available_balance unchanged (user cannot spend uncleared funds)
> ```
>
> **Step 2a — ACH clears successfully:**
> ```
> POST /transactions/{txn_id}/commit
> { "amount": 20000 }
> → posted_balance increases by 20000, pending_credit decreases by 20000
> → user can now spend the money
> ```
>
> **Step 2b — ACH fails / returned:**
> ```
> POST /transactions/{txn_id}/void
> → pending_credit decreases by 20000, posted_balance unchanged
> → as if the deposit never happened
> ```

#### Example: Hold Expiry

> **Scenario**: A ride-sharing app places a $25 debit hold when a ride starts. If the ride service crashes and never commits/voids, the hold should not lock the user's funds forever.
>
> ```
> POST /accounts/{id}/hold
> {
>   "client_id": "rides-svc",
>   "transaction_id": "ride-5678-auth",
>   "type": "DEBIT",
>   "amount": 2500,
>   "currency": "USD",
>   "expires_at": "2026-03-10T02:00:00Z"   ← 2 hours from now
> }
> ```
> If not committed/voided by 2:00 AM, the system automatically releases the hold:
> `pending_debit` decreases by 2500, transaction status becomes `EXPIRED`.

### FR-7: Reversals
- **FR-7.1**: A client can reverse a previously committed transaction via `POST /transactions/{id}/reverse`.
- **FR-7.2**: A reversal creates a **new** transaction that is linked to the original via a `reversal_of` field. The original transaction is never modified.
- **FR-7.3**: **Full reversal** — reverses the entire original amount. This is the default if no amount is specified.
- **FR-7.4**: **Partial reversal** — reverses a portion of the original amount. The request specifies the reversal amount.
- **FR-7.5**: The **total reversed amount** across all reversals for a transaction cannot exceed the original transaction amount.
- **FR-7.6**: Reversals are only allowed on transactions with status `COMMITTED` (direct credits/debits are implicitly committed).
- **FR-7.7**: A reversal of a credit is a debit (decreases `posted_balance`). A reversal of a debit is a credit (increases `posted_balance`).
- **FR-7.8**: Reversals follow the same account status rules as the corresponding operation. Reversing a credit is a debit — so it requires debit-allowed status. Reversing a debit is a credit — so it requires credit-allowed status.
- **FR-7.9**: Reversals are idempotent. The `(client_id, transaction_id)` on the reversal request is the idempotency key for the reversal itself (not the original transaction's key).
- **FR-7.10**: A reversal cannot itself be reversed. Attempting to reverse a reversal returns an error.

#### Example: Full Reversal (Refund)

> **Scenario**: User paid $30 for an item. They return it. Full refund.
>
> **Original transaction** (already committed):
> ```
> Transaction ID: txn-abc-123
> Type: DEBIT, Amount: 3000, posted_balance_after: 7000
> ```
>
> **Reverse it:**
> ```
> POST /transactions/txn-abc-123/reverse
> {
>   "client_id": "shop-svc",
>   "transaction_id": "refund-abc-123"
> }
> → 201: new transaction
> {
>   "id": "txn-xyz-789",
>   "type": "CREDIT",          ← opposite of original DEBIT
>   "amount": 3000,
>   "reversal_of": "txn-abc-123",
>   "posted_balance_after": 10000
> }
> ```

#### Example: Partial Reversal (Partial Refund)

> **Scenario**: User ordered 3 items for $90. Returns 1 item worth $30. Two separate partial refunds.
>
> **Original transaction**: DEBIT of 9000
>
> **First partial reversal:**
> ```
> POST /transactions/{original_id}/reverse
> {
>   "client_id": "shop-svc",
>   "transaction_id": "partial-refund-1",
>   "amount": 3000
> }
> → 201: CREDIT of 3000, reversal_of = original_id
> → remaining reversible: 9000 - 3000 = 6000
> ```
>
> **Second partial reversal of 3000:**
> ```
> → 201: CREDIT of 3000
> → remaining reversible: 6000 - 3000 = 3000
> ```
>
> **Third attempt to reverse 5000:**
> ```
> → 422: "Reversal amount 5000 exceeds remaining reversible amount 3000"
> ```

#### Example: Reversal Blocked by Account Status

> **Scenario**: Account is `CREDIT_BLOCKED`. User tries to get a refund (reversal of a debit = credit).
>
> ```
> POST /transactions/{debit_txn_id}/reverse
> → 422: "Account status CREDIT_BLOCKED does not allow credits"
> ```
> The client must first change the account status to `ACTIVE` before processing the refund.

### FR-8: Balance Constraints
- **FR-8.1**: Each account can have optional balance constraints configured at creation or updated later:
  | Constraint | Default | Description |
  |---|---|---|
  | `max_balance` | *null (unlimited)* | Maximum `posted_balance` allowed. Credits that would exceed this are rejected. |
  | `min_balance` | `0` | Minimum `posted_balance` allowed. Debits that would bring balance below this are rejected. |
  | `allow_overdraft` | `false` | If true, debits can bring `posted_balance` below zero (down to `-overdraft_limit`). |
  | `overdraft_limit` | `0` | Maximum negative balance allowed when overdraft is enabled. |
- **FR-8.2**: `max_balance` is checked on credits and credit-hold commits. If `posted_balance + credit_amount > max_balance`, the operation is rejected.
- **FR-8.3**: `min_balance` replaces the default floor of zero. Debits that would bring `posted_balance` below `min_balance` are rejected. Setting `min_balance` to 0 is equivalent to the default "no overdraft" behavior.
- **FR-8.4**: When `allow_overdraft` is true, the effective floor becomes `-overdraft_limit` instead of `min_balance`. Both `allow_overdraft` and `min_balance` cannot be active simultaneously — `allow_overdraft` takes precedence.
- **FR-8.5**: Balance constraints are enforced atomically in the same database transaction as the balance update.
- **FR-8.6**: Constraint violations return a specific error code and include the constraint that was violated.

#### Example: Max Balance (Regulatory Cap)

> **Scenario**: A prepaid wallet in India has a KYC-based cap of ₹10,000 (1000000 paise).
>
> **Account creation:**
> ```
> POST /accounts
> {
>   "client_id": "paytm-svc",
>   "currency": "INR",
>   "primary_owner": "user-123",
>   "max_balance": 1000000
> }
> ```
>
> **Current posted_balance: 900000. User tries to add 200000:**
> ```
> POST /accounts/{id}/credit
> { "amount": 200000, ... }
> → 422: "Credit would exceed max_balance of 1000000 (current: 900000, credit: 200000)"
> ```
>
> **User adds 100000 instead:**
> ```
> → 201: Success. posted_balance = 1000000.
> ```

#### Example: Overdraft

> **Scenario**: A business account is allowed to go negative up to $500 for short-term cash flow.
>
> **Account config:** `allow_overdraft: true`, `overdraft_limit: 50000` (500 dollars in cents)
>
> **Current posted_balance: 10000 (=$100). Debit of 40000 (=$400):**
> ```
> → 201: Success. posted_balance = -30000 (=-$300). Within overdraft limit.
> ```
>
> **Debit of another 30000 (=$300):**
> ```
> → 422: "Debit would exceed overdraft limit (balance would be -60000, limit is -50000)"
> ```

#### Example: Min Balance (Savings Account Floor)

> **Scenario**: A savings account must maintain a minimum balance of $25.
>
> **Account config:** `min_balance: 2500`
>
> **Current posted_balance: 5000. Debit of 3000:**
> ```
> → 422: "Debit would bring balance below min_balance of 2500 (current: 5000, debit: 3000, result: 2000)"
> ```
>
> **Debit of 2500:**
> ```
> → 201: Success. posted_balance = 2500.
> ```

### FR-9: Bulk / Batch Transactions
- **FR-9.1**: A client can submit multiple credit/debit operations in a single API call via `POST /bulk/transactions`.
- **FR-9.2**: All operations in a batch are executed atomically — either **all succeed** or **all fail** (single database transaction).
- **FR-9.3**: Each entry in the batch has its own `account_id`, `client_id`, `transaction_id`, `type`, `amount`, `currency`, and optional `metadata`.
- **FR-9.4**: Each entry's `(client_id, transaction_id)` is independently idempotent.
- **FR-9.5**: If any single entry fails (insufficient funds, account not found, currency mismatch, etc.), the entire batch is rolled back and the response indicates which entry failed and why.
- **FR-9.6**: Maximum batch size is configurable (default: 100 entries).
- **FR-9.7**: The response includes the result for each entry (transaction details with `posted_balance_after`).
- **FR-9.8**: Batch operations only support direct credit/debit, not holds or reversals. Those must be done individually.

#### Example: Marketplace Payout

> **Scenario**: A marketplace settles daily payouts to 3 sellers. The marketplace's own commission is not modeled in the wallet (it's tracked in their system). Each seller just gets credited.
>
> ```
> POST /bulk/transactions
> {
>   "entries": [
>     {
>       "account_id": "seller-acc-001",
>       "client_id": "marketplace-svc",
>       "transaction_id": "payout-2026-03-10-seller001",
>       "type": "CREDIT",
>       "amount": 150000,
>       "currency": "USD",
>       "metadata": { "payout_date": "2026-03-10", "order_count": 12 }
>     },
>     {
>       "account_id": "seller-acc-002",
>       "client_id": "marketplace-svc",
>       "transaction_id": "payout-2026-03-10-seller002",
>       "type": "CREDIT",
>       "amount": 89000,
>       "currency": "USD"
>     },
>     {
>       "account_id": "seller-acc-003",
>       "client_id": "marketplace-svc",
>       "transaction_id": "payout-2026-03-10-seller003",
>       "type": "CREDIT",
>       "amount": 230000,
>       "currency": "USD"
>     }
>   ]
> }
> → 201: all 3 credited atomically
> ```

#### Example: Batch Failure (Atomic Rollback)

> **Scenario**: Same payout, but seller-acc-002 has status `CREDIT_BLOCKED`.
>
> ```
> → 422:
> {
>   "error": "Batch failed at entry index 1",
>   "failed_entry": {
>     "index": 1,
>     "account_id": "seller-acc-002",
>     "transaction_id": "payout-2026-03-10-seller002",
>     "code": "ACCOUNT_NOT_ACTIVE",
>     "message": "Account status CREDIT_BLOCKED does not allow credits"
>   }
> }
> → No entries are committed. seller-acc-001 and seller-acc-003 are also rolled back.
> ```

### FR-10: Idempotency
- **FR-10.1**: Credit, debit, hold, commit, void, reverse, and bulk APIs are all idempotent.
- **FR-10.2**: Idempotency is scoped by `(client_id, transaction_id)` — the same transaction_id from the same client always produces the same result.
- **FR-10.3**: Different clients may use the same transaction_id independently without collision.
- **FR-10.4**: On an idempotent replay, the original transaction is returned without re-executing the operation.
- **FR-10.5**: For reversals, the idempotency key is on the *reversal request*, not the original transaction. This means you can reverse a transaction and the reversal itself has its own idempotency key.
- **FR-10.6**: For bulk operations, if the exact same batch (all entries with same client_id + transaction_id) is submitted again and all were previously committed, the original results are returned.

---

## Non-Functional Requirements

### NFR-1: Performance
- **NFR-1.1**: Target throughput: 10,000 transactions per second (mixed credit + debit + holds).
- **NFR-1.2**: P99 latency target: < 10ms for credit/debit operations under normal load.
- **NFR-1.3**: No hot-account bottleneck — contention is per-user-account, not on shared system accounts.
- **NFR-1.4**: Bulk operations should be proportional in latency to batch size (not N individual round-trips).

### NFR-2: Correctness & Safety
- **NFR-2.1**: Balance updates and transaction inserts are atomic (single database transaction).
- **NFR-2.2**: No double-spending: concurrent debits on the same account must not overdraw beyond configured limits.
- **NFR-2.3**: No double-counting: concurrent credits must not result in incorrect balances.
- **NFR-2.4**: Balance constraints (min, max, overdraft) are enforced at the database level as a safety net.
- **NFR-2.5**: Hold expiry must be processed reliably — an expired hold must not remain in PENDING state.

### NFR-3: Data Integrity
- **NFR-3.1**: Transactions are append-only — no updates or deletes on the transactions table (status transitions are the sole exception for hold lifecycle).
- **NFR-3.2**: The `posted_balance_after` field provides a verifiable audit trail.
- **NFR-3.3**: Idempotency constraint is enforced at the database level (UNIQUE constraint).
- **NFR-3.4**: Reversals are always linked to their original transaction — the chain is traceable.

### NFR-4: Deployment
- **NFR-4.1**: Single fat JAR — no external dependencies beyond PostgreSQL.
- **NFR-4.2**: Configuration via environment variables with sensible defaults.
- **NFR-4.3**: Stateless application tier — horizontally scalable by running multiple instances against the same database.
- **NFR-4.4**: Health check endpoint for load balancer / orchestrator integration.

### NFR-5: Tech Stack
- **NFR-5.1**: Java 17+
- **NFR-5.2**: Vert.x 4 with RxJava3 (non-blocking, event-driven)
- **NFR-5.3**: Reactive PostgreSQL client (no JDBC, no thread-per-connection)
- **NFR-5.4**: PostgreSQL for storage (ACID guarantees)

---

## API Summary

| Method | Endpoint | Description |
|---|---|---|
| POST | `/accounts` | Create account with owners and optional balance constraints |
| GET | `/accounts/:id` | Get account details, all balances, owners, constraints |
| PATCH | `/accounts/:id/status` | Update account status |
| PATCH | `/accounts/:id/constraints` | Update balance constraints |
| POST | `/accounts/:id/owners` | Add a secondary owner |
| DELETE | `/accounts/:id/owners/:userId` | Remove a secondary owner |
| POST | `/accounts/:id/credit` | Direct credit (immediate settlement) |
| POST | `/accounts/:id/debit` | Direct debit (immediate settlement) |
| POST | `/accounts/:id/hold` | Place a hold (debit or credit) |
| POST | `/transactions/:id/commit` | Commit a pending hold (full or partial) |
| POST | `/transactions/:id/void` | Void a pending hold |
| POST | `/transactions/:id/reverse` | Reverse a committed transaction (full or partial) |
| GET | `/accounts/:id/transactions` | List transactions (paginated) |
| POST | `/bulk/transactions` | Batch credit/debit (atomic) |
| GET | `/health` | Health check |

---

## Design Decisions

| Decision | Choice | Rationale |
|---|---|---|
| No double-entry bookkeeping | Single-entry with metadata | Avoids hot-account contention at scale. Accounting views can be derived async from the transaction log. |
| Integer amounts | Stored as BIGINT in smallest currency unit | Eliminates floating-point errors entirely. |
| Idempotency key | `(client_id, transaction_id)` UNIQUE constraint | Multiple clients can independently use the same transaction_id. DB-enforced, race-condition free. |
| Overdraft prevention | `WHERE available_balance >= amount` in UPDATE | Atomic check-and-update in a single SQL statement. |
| Currency validation | In UPDATE WHERE clause | Single query on success path. Follow-up SELECT only on failure to discriminate error. |
| Account ownership | Separate junction table | Supports many-to-many (user to account) with role-based access. |
| Account status | Enum column with transition rules | Simple state machine enforced in application code. |
| Multi-balance | 3 stored columns + 1 computed | `posted_balance`, `pending_debit`, `pending_credit` stored. `available_balance` computed on read. Holds modify pending columns; commits/direct ops modify posted. |
| Hold commit releases full hold | Partial capture supported by committing less | Simplifies accounting: the hold reservation is always fully released on commit. The delta between hold and capture is implicitly returned to available. |
| Reversals are new transactions | Linked via `reversal_of` | Original transaction is immutable. Audit trail shows both the original and the reversal as separate entries. |
| Batch atomicity | Single PG transaction | All-or-nothing. Callers know that either every entry landed or none did. Simplifies error handling for the caller. |

---

## Implementation Status

### What is built

| Area | Status | Notes |
|---|---|---|
| Account CRUD | Done | Create with owners, get with balance + owners |
| Account ownership | Done | Primary + up to 2 secondary, add/remove via API. DB-enforced (unique primary index, max secondary trigger). |
| Account status lifecycle | Done | 5 states, transition rules, status-aware credit/debit |
| Direct credit/debit | Done | Atomic balance update + transaction insert |
| Multi-balance model (FR-4) | Done | `posted_balance`, `pending_debit`, `pending_credit` stored; `available_balance` computed |
| Holds / two-phase (FR-6) | Done | Create, commit (full/partial), void, auto-expiry |
| Reversals (FR-7) | Done | Full and partial, with `reversal_of` linkage and remaining-amount tracking |
| Balance constraints (FR-8) | Done | `max_balance`, `min_balance`, `allow_overdraft`, `overdraft_limit`. DB CHECKs as safety net (NFR-2.4). |
| Bulk transactions (FR-9) | Done | Atomic batch credit/debit, all-or-nothing |
| Idempotency (FR-10) | Done | `(client_id, transaction_id)` UNIQUE, replay returns original |
| Transaction listing | Done | Paginated with limit/offset |
| Single-currency enforcement | Done | Application WHERE clause + DB trigger (defense-in-depth) |
| Health check | Done | `GET /health` |
| Fat JAR packaging | Done | maven-shade-plugin, single deployable artifact |
| Multi-verticle deployment | Done | Deploys N instances = available processors |
| LICENSE (Apache 2.0) | Done | |
| README | Done | Quick start, API reference, balance model, config, design decisions |
| Docker / docker-compose | Done | PostgreSQL + wallet app, auto-migration, seed data for local dev |
| .gitignore | Done | |
| OpenAPI spec | Done | `openapi.yaml` with all endpoints, schemas, error codes |
| CI/CD (GitHub Actions) | Done | Build + test on push/PR |
| Idempotency keys (FR-10) | Done | Separate `idempotency_keys` table with SHA-256 request hash, 72h TTL, param mismatch detection (422). Background reaper. |
| Structured error responses | Done | Error responses include `code`, `error`, `request_id` (correlation ID), and `timestamp`. |
| Canonical request logging | Done | Per-request log line: method, path, status, duration_ms. Rejection logging (WARN) on all mutations. |
| Tests | Done | 79+ unit tests (14 ArchUnit, 34 WalletService, 27 AccountStatus, 4 Account model) + 40+ integration tests (Testcontainers: credit/debit, holds, reversals, concurrency, status, constraints, owners, idempotency, bulk). |
| Structured logging | Done | JSON via logstash-logback-encoder, AsyncAppender. Correlation IDs in MDC. |
| DIP / UoW architecture | Done | Service depends on port interfaces, not Pg* implementations. UnitOfWork manages transaction boundaries. |
| Schema hardening | Done | 18+ DB-level guardrails: triggers (terminal immutability, append-only, currency lock, version increment, column immutability, reversal chain guard, max owners) + CHECKs (balance floor, balance ceiling, min_balance non-negative, overdraft consistency, hold amount positive, balance_after presence). 14 ArchUnit rules. |

### What is NOT built yet

Organized by priority. P2 items are feature gaps vs competitors. P3 items are ecosystem maturity.

---

### P2 — Feature Gaps vs Competitors

These are features that at least one major competitor ships and that real-world users commonly need. Not having them is not a blocker, but having them differentiates the project.

#### P2.1: Webhooks / Event Notifications
- **Gap**: No way for downstream systems to react to wallet events. Integrators must poll the transaction list endpoint to detect changes.
- **What it does**: Fire HTTP webhooks (or publish to a message queue) when events occur: transaction committed, hold created/committed/voided/expired, account status changed, balance threshold crossed.
- **Why it matters**: In real-world architectures, the wallet is one component in a larger system. A payment service needs to know when a debit succeeds. A fraud service needs to know when a hold is placed. A notification service needs to know when balance is low. Without events, every consumer must poll.
- **Action**: Add a `webhooks` table (account_id, event_type, url, secret) and an async event dispatcher that fires HTTP POST with signed payloads after each operation.
- **Competitors**: Blnk (webhooks), Formance (webhooks), Midaz (RabbitMQ events).
- **Effort**: 1–2 weeks.

#### P2.2: Reconciliation Support
- **Gap**: No built-in way to verify that internal balances match external source-of-truth systems (bank statements, payment processor reports).
- **What it does**: Accept an external statement (CSV or API), match each entry against internal transactions by reference/amount/date, and report: matched, unmatched (in wallet but not in statement), missing (in statement but not in wallet), mismatched (amount differs).
- **Why it matters**: The Synapse Financial collapse is the canonical example — $85M in funds went missing because their ledger had no reconciliation against actual bank accounts. For any wallet that interfaces with real banking rails, reconciliation is not optional in production.
- **Action**: Add a reconciliation endpoint or batch job. This is a read-heavy feature — it does not modify balances, only reports discrepancies.
- **Competitors**: Blnk (reconciliation engine, heavily marketed), Formance (reconciliation module).
- **Effort**: 2–3 weeks.

#### P2.3: Observability (Metrics + Tracing)
- **Gap**: No metrics, no distributed tracing. Structured JSON logging and correlation IDs are in place, but operators cannot answer: "What is my P99 latency?", "How many transactions per second am I processing?", "Which account is causing lock contention?"
- **What it does**: Expose Prometheus-compatible metrics (transaction count, latency histograms, error rates, pool utilization) and support OpenTelemetry tracing.
- **Why it matters**: Financial systems require operational visibility. When something goes wrong at 3 AM, operators need dashboards and traces, not log files.
- **Action**: Vert.x has built-in Micrometer support. Add `vertx-micrometer-prometheus` dependency, expose `/metrics` endpoint. Add OpenTelemetry integration for distributed tracing.
- **Competitors**: Midaz ships with Grafana + OpenTelemetry preconfigured. Others have basic metrics.
- **Effort**: 3–5 days.

#### ~~P2.4: Structured Error Responses~~ ✅ DONE
- **Resolved**: Error responses now include `code`, `error`, `request_id` (correlation ID from `X-Correlation-ID`), and `timestamp` (UTC ISO 8601).
- **What it does**: Every error response includes a consistent structure:
  ```json
  {
    "error": "Insufficient funds",
    "code": "INSUFFICIENT_FUNDS",
    "request_id": "req-abc-123",
    "timestamp": "2026-03-10T12:00:00Z",
    "details": {
      "account_id": "...",
      "available_balance": 5000,
      "requested_amount": 8000
    }
  }
  ```
- **Why it matters**: When integrators debug failed API calls, they need context. A bare `"Insufficient funds"` message forces them to look up the account balance separately. Including the relevant state in the error response saves round-trips and support tickets.
- **Action**: Enhance the error handler and `WalletException` to carry contextual details. Add a request ID (generated or from `X-Request-Id` header) to every response.
- **Effort**: 1–2 days.

---

### P3 — Ecosystem Maturity

These items are what separate a "good project" from a "thriving project." They drive adoption beyond early adopters.

#### P3.1: SDK Clients
- **Gap**: No client libraries. Every integrator must write raw HTTP calls, handle error parsing, and implement retry logic themselves.
- **Action**: Generate SDKs from the OpenAPI spec (P1.2) using openapi-generator. Start with JavaScript/TypeScript and Python — the two most common languages for backend API consumers. Publish to npm and PyPI.
- **Competitors**: TigerBeetle ships SDKs in 5 languages (Java, Go, Python, C#, Rust). Others rely on OpenAPI-generated clients or raw HTTP.
- **Effort**: 1 week per language (much less if auto-generated from OpenAPI).

#### P3.2: Example Applications
- **Gap**: No reference implementation showing how to integrate the wallet into a real application.
- **Action**: Build 1–2 minimal example apps:
  - **E-commerce checkout**: Create account → place hold at checkout → commit on shipment → reverse on return
  - **Marketplace payout**: Bulk credit sellers, debit marketplace fee account
- **Effort**: 1 week.

#### P3.3: Documentation Site
- **Gap**: All documentation is in markdown files in the repo. No searchable, navigable documentation site.
- **Action**: Use a static site generator (MkDocs, Docusaurus, or Mintlify — the latter is what Blnk uses) to publish docs. Include: getting started guide, API reference (from OpenAPI), concept explanations (multi-balance, holds, reversals), deployment guide.
- **Competitors**: Blnk (docs.blnkfinance.com), Formance (docs.formance.com), Midaz (docs.lerian.studio), TigerBeetle (docs.tigerbeetle.com). All four have dedicated doc sites.
- **Effort**: 1–2 weeks.

#### P3.4: CONTRIBUTING.md + Developer Guide
- **Gap**: No contribution guidelines. An interested developer does not know how to set up the development environment, what the code style expectations are, or how to submit changes.
- **Action**: Add CONTRIBUTING.md with: dev setup instructions, code style guide, PR process, issue labeling convention.
- **Effort**: 2–4 hours.

#### P3.5: Versioning and Changelog
- **Gap**: No version tagging, no changelog, no release process.
- **Action**: Follow semantic versioning. Tag releases in git. Maintain a CHANGELOG.md. Use GitHub Releases for distribution.
- **Effort**: 1–2 hours per release (ongoing).

---

## Competitive Positioning

### How we compare to existing open-source wallet/ledger projects

| Feature | **This Project** | **Blnk** | **Formance** | **Midaz** | **TigerBeetle** |
|---|---|---|---|---|---|
| **GitHub Stars** | 0 (new) | ~370 | ~1,200 | ~360 | ~15,300 |
| **Language** | Java | Go | Go | Go | Zig |
| **License** | Apache 2.0 | Apache 2.0 | MIT | Apache 2.0 | Apache 2.0 |
| Double-entry | No (by design) | Yes | Yes | Yes | Yes |
| Multi-balance (posted/pending/available) | Yes | Yes | Via DSL | Yes | Yes |
| Holds / two-phase | Yes | Yes | Via Numscript | Yes | Yes |
| Reversals (full + partial) | Yes | Not explicit | Via postings | Not explicit | Linked transfers |
| Balance constraints (min/max/overdraft) | Yes (DB-enforced) | Overdrafts only | Via DSL | Not explicit | Account limits |
| Account status lifecycle (5 states) | Yes | Basic | Basic | Not explicit | Flags-based |
| Bulk/batch transactions | Yes | Yes | Multi-postings | Yes (n:n) | Batch API |
| Idempotency (client-scoped) | Yes | Yes | Yes | Yes | Yes |
| Account ownership model | Yes (DB-enforced) | Not explicit | Not explicit | Not explicit | N/A |
| Docker setup | Yes | Yes | Yes | Yes (full stack) | Yes |
| OpenAPI spec | Yes | Yes | Yes | Yes | N/A |
| Tests | Yes (97 tests) | Yes | Yes | Extensive | Extensive |
| Schema hardening (triggers/CHECKs) | Yes (18+ guardrails) | Not explicit | Not explicit | Not explicit | Built into engine |
| Webhooks/events | Not built | Yes | Yes | Yes (RabbitMQ) | No |
| Reconciliation | Not built | Yes | Yes (module) | Not explicit | No |
| Observability | Structured JSON logs + correlation IDs + canonical request logging + rejection logging | Basic | Basic | Grafana + OTel | Metrics |
| SDKs | Not built | None listed | Via CLI | Postman | 5 languages |
| Docs site | Not built | Yes | Yes | Yes | Yes |
| Programmable DSL | No | No | Yes (Numscript) | Yes | No |

### Where we are stronger

- **Schema hardening**: 18+ DB-level guardrails (triggers + CHECKs) that no competitor documents. Balance floor/ceiling enforced at DB level, append-only ledger, terminal immutability, column immutability on transactions, reversal chain prevention, version increment enforcement, one-primary-owner uniqueness, max-secondary-owner trigger. Most competitors rely solely on application logic.
- **Balance constraints model**: More complete than any competitor (min + max + overdraft with configurable limits). All constraints DB-enforced as safety net (NFR-2.4).
- **Account status lifecycle**: 5 explicit states with enforced transition rules. Competitors have basic active/inactive at best.
- **Partial reversals with tracking**: Remaining-reversible-amount tracking prevents over-reversal. Cleaner than competitors.
- **Hold partial-capture semantics**: Full hold release on partial commit is well-defined. Competitors are ambiguous on this.
- **Idempotency scoping**: `(client_id, transaction_id)` allows independent clients. Well-documented with clear collision semantics.
- **No foreign keys by design**: Referential integrity enforced via triggers and application logic. Avoids FK check overhead on every INSERT/UPDATE at high throughput. Follows the TigerBeetle philosophy of explicit enforcement over implicit constraints.
- **Architecture rigor**: DIP with port/adapter pattern, 14 ArchUnit rules enforced at build time, UnitOfWork abstraction for transaction boundaries. Service layer has zero infrastructure imports.
- **Requirements documentation**: More rigorous and example-driven than any competitor.
- **Single-entry by design**: Avoids hot-account contention that plagues double-entry systems at scale. Explicit design choice, not an omission.

### Where we are weaker

- **No event/webhook system**: Limits integration with larger architectures. Integrators must poll.
- **No reconciliation**: Critical for production financial systems interfacing with banking rails.
- **No Prometheus metrics / OpenTelemetry tracing**: Structured JSON logging is in place, but no `/metrics` endpoint or distributed tracing. Operators cannot get P99 latency or TPS dashboards out of the box.
- **Java in a Go-dominated space**: Not disqualifying (Java has massive enterprise adoption), but means larger memory footprint and slower startup. Docker mitigates this for the end user.
- **No programmable DSL**: Formance's Numscript is a unique differentiator. Not clear if this is needed for our target audience (simpler use cases).
- **No SDK clients**: Integrators must use raw HTTP. OpenAPI spec enables auto-generation.
- **No documentation site**: All docs are in-repo markdown. No searchable/navigable docs site.
