# Implementation Review Checklist

10 major changes reviewed together. For each: verified the implementation, checked for gaps, and confirmed the decision was sound.

---

## 1. Repository Interface Refactor (DIP / Unit of Work)

**What changed**: Extracted `AccountRepositoryPort`, `TransactionRepositoryPort`, `ReadOnlyAccountRepositoryPort`, `ReadOnlyTransactionRepositoryPort`, `UnitOfWork` interfaces. Created `PgUnitOfWork`. Renamed implementations to `Pg*Repository`. Service depends only on ports.

**Review outcome**:
- [x] Port interfaces are clean of infrastructure types
- [x] UnitOfWork returns `Maybe<T>` — callers decide what "empty" means via explicit `.toSingle()` at each call site
- [x] Read-only repos correctly separated from transactional repos
- [x] PgUnitOfWork creates connection-scoped repo instances per transaction

**Changes made during review**: Changed `UnitOfWork.execute()` return type from `Single<T>` to `Maybe<T>` to make the contract explicit.

**Status**: Reviewed ✓

---

## 2. Model Immutability

**What changed**: Removed `fromRow()` static factory methods and setters from Account, Transaction, AccountOwner. All fields `final` with all-args constructors. Row mapping moved to `Pg*Repository` implementations as private static methods.

**Review outcome**:
- [x] All model fields are `final`
- [x] `setOwners()` removed, replaced with `withOwners()` copy method
- [x] `owners` stored as `Collections.unmodifiableList()` — prevents external mutation
- [x] Mappers handle nullable SQL columns with `getValue()` + cast

**Changes made during review**: Removed `setOwners()`, added `withOwners()` returning a new Account copy.

**Status**: Reviewed ✓

---

## 3. SELECT FOR UPDATE (Pessimistic Locking)

**What changed**: Added `findByIdForUpdate()` to both account and transaction ports/repos. Used in `updateStatus`, `addSecondaryOwner`, `commitHold`, `voidHold`, `reverse`, `updateConstraints`.

**Review outcome**:
- [x] All critical read-then-write paths use FOR UPDATE
- [x] `removeSecondaryOwner` lacks FOR UPDATE but is harmless — only removes SECONDARY owners, second concurrent delete is a no-op, no data corruption possible
- [x] No deadlock risk — methods that lock transactions (commitHold, voidHold) use atomic UPDATE on accounts (no SELECT FOR UPDATE), so no cross-resource lock ordering conflict
- [x] `expireSingleHold` correctly uses write-as-check pattern (`markExpired` with `WHERE status = 'PENDING'`) instead of FOR UPDATE

**Status**: Reviewed ✓ — no changes needed

---

## 4. AuthHandler + CorrelationIdHandler

**What changed**: Created `AuthHandler` (validates `X-API-Key` header against configured set) and `CorrelationIdHandler` (reads/generates `X-Correlation-ID`, puts in MDC, echoes in response). Both wired as middleware in MainVerticle.

**Review outcome**:
- [x] Auth handler logic is sound for service-to-service auth
- [x] Health check is registered before auth middleware — unauthenticated by design
- [ ] MDC is thread-local, not safe on Vert.x event loops — needs Reactiverse Contextual Logging (`ContextualData.put()` instead of `MDC.put()`)
- [ ] API key comparison uses `Set.contains()` (not timing-safe) — low risk for high-entropy keys but noted

**Changes made during review**: Added startup warning when `API_KEYS` is not configured (API runs unauthenticated).

**Future work**: Replace `MDC.put()` with Reactiverse Contextual Logging library.

**Status**: Reviewed ✓

---

## 5. IdempotencyService DIP Refactor + Wiring

**What changed**: Extracted `IdempotencyPort` interface, created `PgIdempotencyRepository`. Refactored `IdempotencyService` to delegate to port. Added `withIdempotency()` wrapper in WalletService for credit/debit/hold/reverse. Added reaper timer in MainVerticle.

**Review outcome**:
- [x] `PgIdempotencyRepository` uses pool directly (not UoW) — correct, idempotency checks are outside business transactions
- [x] Race in `withIdempotency` (two concurrent requests both pass `check()`) is safe — DB `UNIQUE(client_id, transaction_id)` on transactions table is the true guard; `record()` returns boolean but is ignored, second request fails at DB level and falls through to `handleIdempotency`
- [x] `setResponseId` failure doesn't lose the transaction result (`.onErrorReturnItem(txn)`)
- [x] Reaper's `ctid`-based DELETE with LIMIT is standard Postgres batch deletion pattern
- [x] Request body hash is industry standard (Stripe, Square, IETF RFC) — catches client bugs where retry mutates amount. Documented in `docs/API_QUICKSTART.md`
- [ ] `hashRequest` uses `JsonObject.encode()` which serializes in insertion order — different key ordering produces different hashes. Low priority since same client code produces same order.

**Status**: Reviewed ✓ — no changes needed

---

## 6. updateConstraints Validation

**What changed**: Added `findByIdForUpdate` + validation that `maxBalance >= currentBalance` and `availableBalance >= effectiveFloor` before applying constraint changes.

**Review outcome**:
- [x] `getAvailableBalance()` (posted - pendingDebit) is correct for floor check — worst-case if all holds commit
- [x] Posted balance (not posted + pendingCredit) is correct for max check — pending credits are not guaranteed
- [x] Balance check asymmetry documented in `docs/DESIGN_PRINCIPLES.md`

**Changes made during review**:
- New error code `CONSTRAINT_CONFLICTS_WITH_BALANCE` — distinct from `MAX_BALANCE_EXCEEDED` / `MIN_BALANCE_VIOLATED` which are for transaction-time violations
- Added negative value validation for `minBalance`, `overdraftLimit`, `maxBalance` in both `createAccount` and `updateConstraints`
- Updated unit and integration tests for new error code

**Status**: Reviewed ✓

---

## 7. ArchUnit Expansion (7 -> 14 rules)

**What changed**: Added rules for model-no-sqlclient, services-must-not-depend-on-repo-impls, and others. Total 14 architectural rules enforced at build time.

**Review outcome**:
- [x] `services_must_not_depend_on_repo_impls` correctly targets `com.wallet.repository` (exact package, not sub-packages) — allows port dependencies while blocking implementation dependencies
- [x] All 14 rules are structurally correct — preventive guardrails (pass when no violations exist)
- [x] Handler layer fully covered: no repo access, no Pool, no PgException
- [ ] Cannot enforce `.subscribe()` / `.blockingGet()` bans via ArchUnit (class-level, not method-level) — left to code review

**Status**: Reviewed ✓ — no changes needed

---

## 8. Business Event Logging

**What changed**: Added INFO-level logs for `commitHold`, `voidHold`, `expireSingleHold`, `updateConstraints`. Pre-existing: `account_created`, `status_changed`, `owner_added`, `owner_removed`, all transaction inserts via `buildAndInsertTxn`.

**Review outcome**:
- [x] All logs use consistent structured `key=value` format
- [x] No sensitive data leaked (account IDs, amounts, user IDs are acceptable; no API keys)
- [x] `doOnSuccess`/`doOnError` are pure side effects — don't alter stream or interfere with error propagation
- [x] `buildAndInsertTxn` logs every transaction insert as canonical audit line

**Status**: Reviewed ✓ — no changes needed

---

## 9. Rejection Logging

**What changed**: Added WARN-level `.doOnError()` logging on all mutation methods.

**Review outcome**:
- [x] `DUPLICATE_TRANSACTION` filtered on idempotent endpoints (credit, debit, hold, reverse) — avoids noisy warnings on normal retries
- [x] Non-idempotent endpoints (updateStatus, commitHold, etc.) don't filter — correct, `DUPLICATE_TRANSACTION` can't occur
- [x] `doOnError` doesn't interfere with error propagation (pure side effect)
- [x] Read-only methods (`getAccount`, `listTransactions`) have no rejection logging — 404 on GET is normal, not a rejection

**Status**: Reviewed ✓ — no changes needed

---

## 10. WalletService Unit Tests (51 tests) + IdempotencyServiceTest (4 tests)

**What changed**: Created comprehensive Mockito-based unit tests for all 15 WalletService public methods. Created IdempotencyServiceTest for hashRequest. UnitOfWork mocked to execute function directly with mock repos.

**Review outcome**:
- [x] UnitOfWork mock accurately simulates real behavior — executes function, returns `Maybe`, callers add `.toSingle()`
- [x] Tests cover both happy paths and error paths across all operations
- [x] Lenient `acctRepo.findById()` stub is a test workaround for `switchIfEmpty` eager evaluation — Mockito-specific, not a production issue (real Pool returns `Maybe.empty()`, never null)
- [x] Fixing with `Maybe.defer()` in production code is possible but adds wrapping everywhere for a Mockito-only problem — acceptable trade-off

**Changes made during review**: Added 3 tests — `voidNotFound`, `debitCurrencyMismatch`, `debitAccountNotActive`. Total: 51 WalletService tests.

**Status**: Reviewed ✓
