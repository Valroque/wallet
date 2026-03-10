# Wallet Service — Development Guide

For detailed rationale behind each principle, see [docs/DESIGN_PRINCIPLES.md](docs/DESIGN_PRINCIPLES.md).

## Architecture

4-layer architecture: **Handler → Service → Repository Interface → Repository Implementation → Database**

- **Handlers** (`com.wallet.handler`): HTTP parsing, input shape validation, response formatting. NEVER import from `com.wallet.repository`. NEVER hold a `Pool`/`SqlConnection` reference. NEVER contain business rules.
- **Service** (`com.wallet.service`): Business logic, transaction boundaries, domain validation. ALL mutations go through service. Uses repository interfaces only — MUST NOT know about Postgres, `SqlConnection`, `Pool`, or any infrastructure type. MUST NOT depend on `io.vertx.rxjava3.ext.web`.
- **Repository interfaces** (ports): Define data access contracts using only domain types and RxJava3 return types. NO `SqlConnection`, `Pool`, `Row`, `Tuple`, or any Vert.x SQL type in signatures. These are the abstraction boundary between business logic and infrastructure.
- **Repository implementations** (adapters): Implement the interfaces using Vert.x reactive Postgres client. Own all SQL strings. Receive `SqlConnection` via constructor (from `UnitOfWork`), not via method parameters.
- **Model** (`com.wallet.model`): POJOs, enums, serialization. MUST NOT depend on handler, service, or repository.
- **Error** (`com.wallet.error`): `ErrorCode` enum + `WalletException`. Shared across all layers.

Dependencies flow **downward only**: Handler → Service → Repository Interface ← Repository Impl. No circular dependencies. The service depends on abstractions, not concretions (DIP).

## Core Design Principles

These principles are non-negotiable. Every code change must follow them.

### 1. Dependency Inversion (DIP)
The service layer depends on repository **interfaces**, never on implementations. Infrastructure types (`SqlConnection`, `Pool`, `Row`, `Tuple`) must NEVER appear in interfaces or service code. This enables testability and prevents leaky abstractions.

### 2. Unit of Work
Transaction boundaries are managed by a `UnitOfWork` abstraction. The service calls `unitOfWork.execute(repos -> ...)` to run operations atomically. Individual repository methods do NOT receive connections — the UnitOfWork binds a connection to repository instances via constructor injection.

### 3. Single Source of Truth for Business Rules
Business rules live ONLY in the service layer. Handlers validate input shape (required fields, format). Services validate business constraints (owner limits, status transitions, amount > 0). NEVER duplicate a business rule in the handler — if the limit changes, only the service should need updating.

### 4. Reactive Error Propagation
ALL error signaling MUST use `Single.error()` / `Maybe.error()`. NEVER throw synchronous exceptions in or before reactive chains. NEVER call `.subscribe()` in the service layer — only handlers subscribe. NEVER call `.blockingGet()` anywhere — it blocks the Vert.x event loop.

### 5. Financial Integrity
- ALL amounts are `long` in minor currency units (cents, paise). NEVER use `float` or `double` for money.
- Every balance mutation produces a transaction row in the same DB transaction.
- Transaction rows in terminal status (COMMITTED, VOIDED, EXPIRED) are immutable — enforced by DB trigger.
- Idempotency is DB-enforced via `UNIQUE(client_id, transaction_id)`.

### 6. Transaction Safety
- Multi-step mutations MUST be atomic (single DB transaction).
- Read-then-write sequences MUST be in the same transaction to prevent race conditions.
- Repository mutation methods operate on a transactional connection provided by UnitOfWork, never on a raw pool.

### 7. Null Safety
- SQL nullable columns: use `row.getValue("col")` and cast. NEVER use `row.getLong()` for nullable longs (returns 0 for NULL).
- Nullable Long fields in models: use `Long` (boxed), not `long` (primitive).

## Build & Test

```bash
mvn verify          # build + all tests (unit, architecture, integration)
mvn compile         # compile only
docker-compose up   # local dev with PostgreSQL
```

Java 17, Vert.x 4.5.11, RxJava3, reactive Postgres client, JUnit 5, Testcontainers, ArchUnit.

## Automated Guardrails (ArchUnit)

| Rule | What it prevents |
|------|-----------------|
| Handlers must not depend on repositories | Service layer bypass |
| Handlers must not depend on Pool | Direct DB access from HTTP layer |
| Handlers must not depend on Pg driver | Postgres details leaking to HTTP layer |
| Services must not depend on Vert.x Web | HTTP coupling in business logic |
| Services must not depend on Vert.x SQL client / Pg driver | Infrastructure leak into business logic (DIP) |
| Services must not depend on Pg* implementations | Concrete coupling (DIP violation) |
| Repository ports must not depend on infrastructure | Leaky abstraction in port interfaces |
| Repositories must not depend on services | Circular dependencies |
| Models must not depend on upper layers | Upward coupling |
| Errors must not depend on any layer | Keep ErrorCode/WalletException standalone |
| No Float/Double in codebase | Floating-point money bugs |
| No BigDecimal in codebase | Inconsistent money representations (we use long) |
| No System.out/PrintStream (except MainVerticle) | Unstructured output bypassing logging |

All 13 rules run as part of `mvn test`. Code that violates these rules will fail the build.

## DB Anti-Tampering Triggers

| Trigger | What it prevents |
|---------|-----------------|
| `trg_prevent_terminal_txn_update` | Updates to COMMITTED/VOIDED/EXPIRED transactions |
| `trg_prevent_txn_delete` | DELETE on transactions (ledger is append-only) |
| `trg_prevent_account_delete` | DELETE on accounts (use CLOSED status instead) |
| `trg_prevent_currency_change` | Changing an account's currency after creation |
| `trg_enforce_version_increment` | Version must increment by exactly 1 per update |
| `trg_enforce_txn_currency_match` | Transaction currency != account currency on INSERT |
| `chk_txn_amount_max` | Amount > 999,999,999,999 (prevents overflow) |

## Review Checklist

Before merging any PR:

- [ ] Service code uses repository interfaces, not implementations
- [ ] No infrastructure types (`SqlConnection`, `Pool`, `Row`) in interfaces or service layer
- [ ] All mutations wrapped in UnitOfWork / `rxWithTransaction`
- [ ] No `.subscribe()` calls in service layer
- [ ] No synchronous throws in reactive chains — use `Single.error()`
- [ ] Nullable SQL columns use `getValue()`, not typed getters
- [ ] Amount validation present in service layer, not just handlers
- [ ] Business rules live in service only, not duplicated in handler
- [ ] Every balance change has a corresponding transaction row
- [ ] No `float`/`double` for monetary values
- [ ] No build artifacts in changeset
- [ ] `mvn verify` passes (includes ArchUnit rules)
