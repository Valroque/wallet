# Design Principles — Wallet Service

This document captures the architectural principles and coding standards for this codebase. Every principle here was derived from a specific bug, code smell, or anti-pattern found during development. Each section explains what the principle is, why it matters, what bug it prevents, and how it's enforced.

---

## Table of Contents

1. [Dependency Inversion & Repository Abstraction](#1-dependency-inversion--repository-abstraction)
2. [Leaky Abstractions](#2-leaky-abstractions)
3. [Unit of Work Pattern](#3-unit-of-work-pattern)
4. [Layer Enforcement](#4-layer-enforcement)
5. [Single Source of Truth for Business Rules](#5-single-source-of-truth-for-business-rules)
6. [Transaction Safety](#6-transaction-safety)
7. [Reactive Error Propagation](#7-reactive-error-propagation)
8. [Financial Integrity](#8-financial-integrity)
9. [Null Safety in SQL Mapping](#9-null-safety-in-sql-mapping)
10. [Immutability of Terminal State](#10-immutability-of-terminal-state)

---

## 1. Dependency Inversion & Repository Abstraction

**Principle**: Dependency Inversion Principle (DIP) — Robert C. Martin, SOLID.

> "High-level modules should not depend on low-level modules. Both should depend on abstractions."

**What it means for us**: The service layer (business logic) must depend on repository **interfaces** (abstractions), not on concrete Postgres-backed implementations. The service must never import, reference, or know about `SqlConnection`, `Pool`, `Row`, `Tuple`, or any Vert.x SQL client type.

**What bug it prevents**: When the service layer holds a `Pool` and passes `SqlConnection` to repository methods, the business logic is permanently coupled to the Vert.x reactive Postgres client. You cannot:
- Unit test the service with a mock/fake repository
- Swap the storage backend (e.g., to an in-memory implementation for testing)
- Reason about business logic without understanding connection management

**How it was discovered**: The original `WalletService` accepted `Pool` in its constructor and threaded `SqlConnection` through every method call to repositories. Every service method contained infrastructure concerns mixed with business logic.

**How it's enforced**:
- Repository interfaces (ports) are defined with only domain types in their signatures
- ArchUnit rule: `services must not depend on io.vertx.rxjava3.sqlclient`
- Code review checklist item: "No infrastructure types in interfaces or service layer"

**Prior art**:
- **Spring Framework**: Services depend on repository interfaces (`JpaRepository<T, ID>`); connection management is handled by Spring's `@Transactional` AOP proxy + ThreadLocal. The service never sees a `Connection`.
- **.NET Entity Framework**: `DbContext` acts as both Unit of Work and repository factory. Services receive it via DI; individual `DbSet<T>` collections are the repository interfaces.
- **Clean Architecture (Uncle Bob)**: Defines "Gateways" — interfaces in the use-case layer that the infrastructure layer implements. The interface speaks only in domain types.
- **Hexagonal Architecture (Alistair Cockburn)**: Repository interfaces are "driven ports"; Postgres implementations are "driven adapters". The domain core has no outward dependencies.

---

## 2. Leaky Abstractions

**Principle**: Coined by Joel Spolsky — "All non-trivial abstractions, to some degree, are leaky."

**What it means for us**: When a repository interface exposes `SqlConnection` as a method parameter, that's an infrastructure detail leaking through the abstraction. The interface is supposed to abstract "how data is stored," but instead it tells the caller "you must manage a Postgres connection."

**What bug it prevents**: Tight coupling. If the interface says `Maybe<Account> findById(SqlConnection conn, UUID id)`, every consumer must understand Vert.x connection management. A mock implementation must create a fake `SqlConnection`. A Redis-backed implementation would have to accept a `SqlConnection` it doesn't use.

**How it was discovered**: The `AccountRepository` had two overloads for every method — one taking `Pool` (for reads) and one taking `SqlConnection` (for writes in transactions). The duplication itself was a code smell pointing to the leaky abstraction.

**The fix**: Repository interfaces accept only domain types. The `SqlConnection` is injected into the implementation via constructor (from the Unit of Work), not passed per-method by the caller.

**How it's enforced**:
- Repository interface files must not import anything from `io.vertx.rxjava3.sqlclient`
- ArchUnit rule prevents service layer from depending on SQL client types
- No method in a repository interface should have a parameter whose type comes from an infrastructure library

---

## 3. Unit of Work Pattern

**Principle**: Unit of Work — Martin Fowler, Patterns of Enterprise Application Architecture (PoEAA).

> "Maintains a list of objects affected by a business transaction and coordinates the writing out of changes."

**What it means for us**: The Unit of Work owns the database transaction. It opens a connection, begins a transaction, creates repository instances bound to that connection, passes them to the business logic, and commits or rolls back based on the result.

The service layer calls:
```java
unitOfWork.execute(repos -> {
    // repos.accounts() and repos.transactions() are bound to the same connection
    return repos.accounts().creditBalance(id, amount, currency)
            .flatMap(account -> repos.transactions().insert(txn));
});
```

The service never sees `SqlConnection`. It only sees the `UnitOfWork` interface and repository interfaces.

**What bug it prevents**:
- **Race conditions**: Without UoW, a service might read via `Pool` (one connection) and write via `Pool` (different connection), creating a TOCTOU race. The `removeSecondaryOwner` bug was exactly this — `findOwner` and `removeOwner` used separate `Pool` calls.
- **Connection leaks**: Passing connections as parameters makes it easy to forget to close them or to use the wrong connection.
- **Cross-transaction reads**: The `bulkTransact` idempotency fallback used `pool` instead of `conn`, reading outside the transaction and potentially seeing stale data.

**How it was discovered**: Three separate bugs were traced to the same root cause — operations that should have shared a transaction used separate `Pool` calls because there was no abstraction to bind them together.

**How it's enforced**:
- All mutating service methods must go through `UnitOfWork.execute()`
- ArchUnit rule: mutation repository methods must not accept `Pool` as first parameter
- Code review: "All mutations wrapped in UnitOfWork"

**How other frameworks solve this**:
| Framework | Mechanism | Connection hidden via |
|-----------|-----------|---------------------|
| Spring | `@Transactional` AOP proxy | ThreadLocal (`TransactionSynchronizationManager`) |
| .NET EF Core | `DbContext` scoped per-request | DI container (scoped lifetime) |
| Django | `transaction.atomic()` | Connection registry keyed by database alias |
| Spring R2DBC | `@Transactional` on reactive methods | Reactor Context (reactive equivalent of ThreadLocal) |
| **This project (Vert.x)** | `UnitOfWork.execute()` | Closure scope — repos are constructed with `SqlConnection` inside `Pool.withTransaction()` lambda |

Vert.x + RxJava3 has no ThreadLocal equivalent (reactive chains switch threads) and no Reactor Context. The closure-based factory pattern is the recommended approach.

---

## 4. Layer Enforcement

**Principle**: Layered Architecture — dependencies flow downward only.

```
Handler → Service → Repository Interface ← Repository Impl (infrastructure)
                  → Model (shared)
```

**Rules**:
- Handlers depend on Service and Model. NEVER on Repository or infrastructure.
- Services depend on Repository Interfaces and Model. NEVER on Handlers, Repository Implementations, or Vert.x Web.
- Repository Interfaces depend on Model only. NEVER on Service, Handler, or infrastructure.
- Repository Implementations depend on Repository Interfaces, Model, and Vert.x SQL client.
- Models depend on nothing above them.

**What bug it prevents**:
- `AccountHandler.get()` originally called `accountRepo.findById()` directly, bypassing the service layer. Any future service-level logic (auth, audit, caching) would not apply to reads.
- `TransactionHandler` held `TransactionRepository` and `Pool` directly for the `list()` endpoint — same bypass.

**How it's enforced**: 7 ArchUnit rules run on every `mvn test`:
1. Handlers must not depend on repositories
2. Handlers must not depend on Pool
3. Services must not depend on Vert.x Web
4. Repositories must not depend on services
5. Models must not depend on upper layers
6. No Float/Double in codebase
7. Mutation repo methods must take SqlConnection (not Pool)

---

## 5. Single Source of Truth for Business Rules

**Principle**: DRY (Don't Repeat Yourself) applied to business validation.

**What it means for us**: Business rules (e.g., "maximum 2 secondary owners", "amount must be positive", "valid status transitions") live in the service layer ONLY. Handlers validate input **shape** (is it a valid UUID? is the currency 3 characters? is the body present?). Handlers do NOT validate business constraints.

**What bug it prevents**: `AccountHandler.create()` checked `secondaryArr.size() > 2` AND `WalletService.addSecondaryOwner()` checked `count >= 2`. If the limit changed from 2 to 3, you'd have to update both places. In practice, one gets missed.

**Rule of thumb**:
- **Handler validates**: required fields exist, correct types, format (UUID, ISO currency, ISO date)
- **Service validates**: amounts > 0, owner limits, status transition rules, balance sufficiency, constraint enforcement

**How it's enforced**: Code review checklist item. No automated rule (would require semantic analysis), but the ArchUnit layer rules prevent the most common path — if the handler can't access the repo, it can't check counts itself.

---

## 6. Transaction Safety

**Principle**: ACID transactions for multi-step mutations.

**Rules**:
- Any operation that involves a read followed by a write MUST be in the same transaction.
- Any operation that touches multiple tables MUST be in the same transaction.
- Idempotency lookups within a transaction MUST use the same connection (not `Pool`).

**What bug it prevents**:
- `removeSecondaryOwner()` did `findOwner(Pool)` then `removeOwner(Pool)` — two separate connections. Between the check and the delete, another request could modify the owner list.
- `bulkTransact()` idempotency fallback used `Pool` instead of `conn` — reading outside the transaction, potentially seeing stale or inconsistent data.
- `updateStatus` and `updateConstraints` originally used `Pool` for mutations without wrapping in a transaction — allowing partial failures.

**How it's enforced**:
- UnitOfWork pattern ensures all writes share a connection
- ArchUnit rule: mutation repo methods must not accept `Pool`
- DB-level CHECK constraints as a safety net

---

## 7. Reactive Error Propagation

**Principle**: Consistent error handling in reactive chains.

**Rules**:
- ALL error signaling in the service layer uses `Single.error()` / `Maybe.error()` / `Completable.error()`.
- NEVER throw synchronous exceptions inside service methods. Use reactive error types.
- NEVER call `.subscribe()` in the service layer — only handlers subscribe (they are the terminal consumers).
- NEVER call `.blockingGet()`, `.blockingSubscribe()`, or any blocking operation — it blocks the Vert.x event loop thread, causing latency spikes or deadlocks under load.

**What bug it prevents**: `validateAmount()` originally used `throw new WalletException(...)` — a synchronous exception before the reactive chain started. While this technically works (the caller catches it), it's inconsistent with every other error path and creates a trap: if someone copies this pattern inside a `flatMap` lambda, the reactive chain breaks silently because RxJava does not propagate uncaught exceptions from lambdas the same way.

**How it's enforced**: Code review. Potential future ArchUnit rule: service methods should not contain `throw` statements.

---

## 8. Financial Integrity

**Principle**: Defense in depth for money handling.

**Rules**:
- ALL monetary amounts are `long` representing the smallest currency unit (cents, paise). NEVER use `float`, `double`, or `BigDecimal` for amounts in this codebase. Integer arithmetic eliminates floating-point precision errors entirely.
- Amount validation (`> 0`) exists in the service layer, not just handlers. Even if a handler validates, the service must independently verify — a future internal caller may bypass handlers.
- Every balance mutation (change to `posted_balance`, `pending_debit`, `pending_credit`) MUST produce a corresponding transaction row in the same DB transaction. This ensures the transaction log is the complete audit trail and balances can be reconstructed from it.
- The DB enforces `CHECK (amount > 0)` on the transactions table as a final safety net.

**What bug it prevents**:
- Handlers validated amounts, but `WalletService.credit()` accepted raw `long amount` with no guard. A future internal caller (e.g., a scheduled job, a new endpoint) could pass `amount = 0` and corrupt the ledger.
- No `float`/`double` rule prevents the classic `0.1 + 0.2 != 0.3` floating-point bug that has caused real-world financial losses.

**How it's enforced**:
- ArchUnit rule: no `Double` or `Float` dependencies in `com.wallet`
- DB constraint: `CHECK (amount > 0)` on transactions table
- Service-layer `validateAmount()` as defense in depth

**Prior art**: Stripe, Square, and virtually all payment processors use integer cents internally. TigerBeetle (a financial transactions database) enforces integer amounts at the protocol level.

### Balance check semantics for constraint updates

When `updateConstraints` validates that new constraints don't conflict with the current account state, it uses different balance metrics for floor vs ceiling checks:

- **Max balance check**: uses `postedBalance` (not `postedBalance + pendingCredit`). Pending credits are not guaranteed — they can be voided before settling. If we included pending credits, we could reject a valid constraint change based on credits that never materialize. The max_balance cap is enforced again at credit commit time, so there is no gap.
- **Min balance / overdraft floor check**: uses `availableBalance` (`postedBalance - pendingDebit`). This is the worst-case balance if all outstanding debit holds commit. This is conservative — it ensures the new floor won't be violated even if every pending debit settles.

This asymmetry is intentional: floor checks are pessimistic (assume the worst), ceiling checks are optimistic (only count confirmed funds).

---

## 9. Null Safety in SQL Mapping

**Principle**: Explicit null handling at the persistence boundary.

**Rule**: For SQL nullable columns, ALWAYS use `row.getValue("col")` and cast. NEVER use typed getters like `row.getLong("col")` for nullable columns — Vert.x returns `0` for SQL `NULL`, which is indistinguishable from an actual `0` value.

**What bug it prevented**: `Account.fromRow()` used `row.getLong("max_balance")` for the nullable `max_balance` column. When the DB value was `NULL`, it returned `0L` instead of `null`. The code then wrapped the fix in a fragile try-catch to detect the null case. The correct approach:
```java
// WRONG — returns 0 for NULL
a.maxBalance = row.getLong("max_balance");

// RIGHT — preserves null
Object val = row.getValue("max_balance");
a.maxBalance = val != null ? ((Number) val).longValue() : null;
```

**How it's enforced**: Code review checklist. For model fields that map to nullable columns, use `Long` (boxed) not `long` (primitive) in the Java model.

---

## 10. Immutability of Terminal State

**Principle**: Append-only ledger integrity.

**Rule**: Transaction rows in terminal status (COMMITTED, VOIDED, EXPIRED) must NEVER be updated. Only PENDING transactions may transition (to COMMITTED, VOIDED, or EXPIRED). This is enforced at the database level via a trigger.

**Why it matters**: In a financial system, the transaction log is the audit trail. If a committed transaction can be silently modified after the fact, you lose the ability to reconstruct historical balances and detect tampering. The Synapse Financial collapse ($85M in unreconciled funds) is a cautionary tale of what happens when ledger integrity is not enforced.

**How it's enforced**:
- Postgres trigger `trg_prevent_terminal_txn_update` raises an exception on any UPDATE to a row where `status IN ('COMMITTED', 'VOIDED', 'EXPIRED')`
- Application code: `TransactionRepository.updateStatus()` includes `WHERE status = 'PENDING'` as a belt-and-suspenders check

---

## Summary: Bug → Principle → Guardrail

| Bug Found | Root Cause | Principle | Guardrail |
|-----------|-----------|-----------|-----------|
| Handler called repo directly | No layer enforcement | Layered Architecture | ArchUnit: handlers must not depend on repos |
| Service held `Pool` and `SqlConnection` | Infrastructure leak | DIP / Leaky Abstraction | Repository interfaces with no infra types |
| `removeOwner` race condition | Two Pool calls, no shared txn | Unit of Work | UoW pattern; ArchUnit: mutations must use SqlConnection |
| `bulkTransact` idempotency read stale data | `Pool` used inside `withTransaction` | Transaction Safety | Fixed to use `conn`; UoW prevents this class of bug |
| `validateAmount` threw synchronously | Mixed error paradigms | Reactive Error Propagation | Code review; `Single.error()` only |
| Handler duplicated owner limit check | Business rule in two places | Single Source of Truth | Handler validates shape, service validates rules |
| `maxBalance` null returned as 0 | `getLong()` on nullable column | Null Safety | `getValue()` + cast pattern |
| No guard on terminal txn updates | Missing DB constraint | Immutability of Terminal State | Postgres trigger |
| Amounts could use float/double | No type enforcement | Financial Integrity | ArchUnit: no Float/Double |
| `dependency-reduced-pom.xml` committed | Build artifact in source | Build Hygiene | CI check + `.gitignore` |

---

## References

- Robert C. Martin, *Clean Architecture* (2017) — DIP, layer rules, Gateway interfaces
- Martin Fowler, *Patterns of Enterprise Application Architecture* (2002) — Unit of Work, Repository
- Alistair Cockburn, *Hexagonal Architecture* (2005) — Ports and Adapters
- Joel Spolsky, *The Law of Leaky Abstractions* (2002)
- Brandur Leach, *Implementing Stripe-like Idempotency Keys in Postgres* — idempotency pattern
- Vert.x Documentation, *Simplified Database Transaction Management with the Vert.x RxJava API*
- Spring Framework — `@Transactional` + ThreadLocal as UoW implementation
- .NET Entity Framework — `DbContext` as UoW
- Django — `transaction.atomic()` as UoW
- TigerBeetle — integer-only financial transactions database
