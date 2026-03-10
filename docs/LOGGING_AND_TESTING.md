# Logging & Testing — Principles, Evaluation, and Action Items

This document captures best practices for logging and testing in financial services, evaluates our current codebase against them, and defines the action items to close gaps.

---

## Part 1: Logging & Observability

### 1.1 Structured Logging (JSON)

**Principle**: Production logs must be structured (JSON), not plain text. Log aggregation tools (Elasticsearch, Splunk, Datadog) parse JSON natively. Plain text requires fragile regex extraction and breaks on multi-line messages.

**Current state**: Structured JSON logging is DONE via `logstash-logback-encoder`. Logs are output in JSON format with indexed fields.

**Target**: Use `logstash-logback-encoder` for JSON output with indexed fields:
```json
{
  "@timestamp": "2026-03-10T14:22:01.334Z",
  "level": "INFO",
  "logger": "com.wallet.service.WalletService",
  "message": "txn completed",
  "account_id": "acc_001",
  "transaction_id": "txn_abc",
  "type": "CREDIT",
  "amount": 5000,
  "balance_after": 15000,
  "correlation_id": "req-xyz-789"
}
```

**Action**: DONE.

**Prior art**: Stripe uses structured canonical log lines. Every major payment processor uses JSON logging in production.

---

### 1.2 Correlation IDs

**Principle**: Every log line in a request's lifecycle must carry a correlation ID so the full trace can be reconstructed. In reactive systems, `ThreadLocal`-based MDC does not work because operations switch threads.

**Current state**: CorrelationIdHandler is implemented — reads/generates X-Correlation-ID header, sets in MDC, echoes in response.

**Target**: Generate a correlation ID per request (or accept from `X-Correlation-Id` header), propagate through the reactive chain, and include in every log line.

**Reactive challenge**: Standard SLF4J MDC uses `ThreadLocal`. Vert.x event loop threads handle many concurrent requests interleaved. MDC values will cross-contaminate between requests.

**Solution**: Use `reactiverse-contextual-logging` library, which stores context in Vert.x's `localContext` data map instead of `ThreadLocal`. Data is automatically restored when async result handlers fire.

**Action**: DONE.

---

### 1.3 Canonical Log Lines (Stripe Pattern)

**Principle**: In addition to per-step logging, emit exactly **one comprehensive log line per request** at the end of the request lifecycle. This "canonical line" is a wide, dense event containing every important dimension: HTTP method, path, status code, duration, account ID, transaction ID, error code, idempotency key.

**Why it matters**: One line per request gives you a queryable "fact table." You can answer "how many debits failed with INSUFFICIENT_FUNDS in the last hour" with a single query.

**Current state**: We log individual transaction inserts (`buildAndInsertTxn`) and idempotent hits, but there's no single summary line per request with HTTP context, timing, and outcome.

**Action**: Add a handler middleware that captures request start time, and an after-handler that emits the canonical line with all dimensions.

---

### 1.4 Log Levels Policy

**Principle**: In a financial service, every money-movement state change must be visible in production logs (INFO) without enabling DEBUG.

| Level | What to log |
|-------|-------------|
| **ERROR** | Failures requiring investigation; data integrity threats. DB write failures, unhandled exceptions, balance invariant violations. |
| **WARN** | Recovered anomalies. Idempotent replays, hold expiry failures (retryable), slow queries. |
| **INFO** | Significant business events. Account created, credit/debit completed, hold placed/committed/voided, status changed, reversal processed. |
| **DEBUG** | Technical details (OFF in production). SQL queries, full request/response bodies (PII-stripped). |

**Current state (8 log statements total)**:

| Log statement | Current level | Correct level | Assessment |
|---------------|---------------|---------------|------------|
| Server started on port | INFO | INFO | Correct |
| Deployed verticle instances | INFO | INFO | Correct |
| Hold expiry processing error | WARN | WARN | Correct |
| Failed to expire hold | WARN | WARN | Correct |
| Transaction insert audit | INFO | INFO | Correct |
| Idempotent hit | INFO | INFO | Correct (WARN is also defensible) |
| Unhandled error | ERROR | ERROR | Correct |
| Failed to deploy | ERROR | ERROR | Correct |

**Gaps**: Business event logging is now comprehensive: account creation, status changes, owner add/remove, hold commit/void/expiry, reversals (via txn insert log), constraint updates. All business events log at INFO level.

**Action**: Add INFO-level logging to all business-critical operations in the service layer.

---

### 1.5 What Must NOT Be Logged

**Principle**: Financial services must never log PII, secrets, or sensitive financial data.

| Must NOT log | Reason |
|-------------|--------|
| API keys, tokens, passwords | Security breach risk |
| Full bank account numbers | PCI DSS / financial regulation |
| PII (names, emails, SSNs) | GDPR / privacy regulation |
| Full request/response bodies to external APIs | May contain card data |

**Current state**: Our service stores `client_id` and `user_id` which are opaque identifiers from the caller's system, not PII directly. The `metadata` field (JSONB) could contain anything — callers could put PII in it.

**Action**: Ensure metadata is NEVER logged in its entirety. Log only the metadata keys, not values. Add a PII warning comment in the `metadata` field documentation.

---

### 1.6 Audit Trail vs Operational Logging

**Principle**: These are separate concerns with different retention, mutability, and access requirements.

| Dimension | Operational Logs | Audit Trail |
|-----------|-----------------|-------------|
| Purpose | Debugging, monitoring | Compliance, forensics |
| Mutability | Rotated after 30-90 days | Immutable, append-only |
| Storage | Log aggregator (ELK/Splunk) | Dedicated DB or append-only store |
| Retention | 30-90 days | 1-7+ years (PCI DSS: min 12 months) |

**Current state**: Our `transactions` table effectively serves as the audit trail (append-only for terminal states, enforced by DB trigger). Operational logging goes to stdout. No explicit separation or audit-specific logging.

**Assessment**: The transactions table as audit trail is a valid approach for our scale. The DB trigger for immutability is good. What's missing is logging *failed* operations (rejected debits, invalid transitions) — these don't produce transaction rows but should still be auditable.

**Action**: Log all rejected operations at INFO with the reason code. These are visible in operational logs and can be shipped to long-term storage.

---

### 1.7 Async Appenders

**Principle**: Synchronous logging on the Vert.x event loop blocks it and destroys throughput. All production appenders must be wrapped in an async appender.

**Current state**: Synchronous `ConsoleAppender`. At low throughput this is fine, but under load it will block the event loop.

**Action**: Wrap the console appender in Logback's `AsyncAppender`. Don't use `%class`, `%method`, or `%line` in production (requires generating a stack trace per log call — 30-100x slower).

---

### Logging Gap Summary

| Gap | Severity | Effort |
|-----|----------|--------|
| ~~Plain text logs, not structured JSON~~ | ~~High~~ | DONE |
| ~~No correlation IDs~~ | ~~High~~ | DONE |
| No canonical log line per request | Medium | 2-3 hours |
| Missing INFO logs for some business events | Medium | DONE |
| No async appender | Medium | 30 minutes |
| No PII masking strategy documented | Low | 30 minutes |

---

## Part 2: Testing

### 2.1 Test Pyramid for a Financial Service

**Principle**: Financial services shift the test pyramid toward integration tests compared to the classic 70/20/10 split:

| Layer | Ratio | What to test |
|-------|-------|-------------|
| **Unit** (50-60%) | Pure domain logic | Balance math, status transitions, constraint validation, error code mapping |
| **Integration** (30-40%) | DB queries with real Postgres | Full credit/debit flow, hold lifecycle, idempotency, reversals, concurrency |
| **E2E / API** (5-10%) | Full HTTP lifecycle | Multi-step workflows, OpenAPI contract compliance |

**Current state**: 97 tests total: 14 ArchUnit rules, 34 WalletService unit tests (credit/debit/hold/void/commit/reverse/owner/status/expiry with Mockito), 27 AccountStatus unit tests, 4 Account model unit tests. Integration tests exist but require Docker/Testcontainers to run.

**Assessment**: Unit test coverage for domain logic (status transitions, account model) is progressing. Integration and E2E tests still need expansion.

---

### 2.2 Unit Tests — What to Cover

**Pure domain logic that can be tested without a database:**

| Test class | What to test | Examples |
|-----------|-------------|---------|
| `AccountStatusTest` | Status transition state machine | `ACTIVE.canTransitionTo(FROZEN)` = true, `CLOSED.canTransitionTo(ACTIVE)` = false |
| `AccountTest` | Balance calculations | `getAvailableBalance()` = `posted - pendingDebit`, `getEffectiveFloor()` with/without overdraft |
| `AccountTest` | JSON serialization | `toJson()` includes all four balance fields, null `maxBalance` is omitted |

**These are fast (no IO), deterministic, and catch regressions in core financial math.**

---

### 2.3 Integration Tests — The Critical Layer

**Setup**: Use Testcontainers with a singleton PostgreSQL container. Run the same `migration.sql` as production. TRUNCATE tables between tests.

**Non-negotiable tests for a wallet service:**

| Category | Test | Why it matters |
|----------|------|---------------|
| **Balance invariant** | After every mutating test: `SUM(credits) - SUM(debits) = posted_balance` | Conservation of money. If this breaks, money was created or destroyed. |
| **Double-spend prevention** | 10 threads each debit the full balance simultaneously. Assert exactly 1 succeeds. | The most critical vulnerability in any wallet. |
| **Idempotency** | Send same credit twice with same `(client_id, transaction_id)`. Assert balance changes once. | Network retries must not double-credit. |
| **Hold lifecycle** | Create → commit (full/partial) → verify balance. Create → void → verify balance restored. | Incorrect lifecycle = money locked forever or double-charged. |
| **Reversals** | Credit → reverse (full/partial). Assert balance returns. Assert reversal amount tracking. | Refund correctness. |
| **Currency mismatch** | Credit USD to EUR account. Assert 400 error. | Prevents cross-currency corruption. |
| **Status enforcement** | Debit a FROZEN account. Credit a CREDIT_BLOCKED account. Assert rejection. | Status must actually block operations. |
| **Constraint enforcement** | Credit beyond `max_balance`. Debit below `min_balance`. Debit beyond `overdraft_limit`. | Constraints must actually constrain. |
| **Bulk atomicity** | Batch with one failing entry. Assert no entries committed (all-or-nothing). | Partial batch failures corrupt state. |
| **Hold expiry** | Create hold with past `expires_at`. Trigger expiry. Assert hold voided and balance restored. | Auto-expiry must work. |
| **Owner lifecycle** | Add 3rd secondary owner. Assert rejection. Remove primary. Assert rejection. | Ownership rules must hold. |
| **Terminal immutability** | Attempt UPDATE on a COMMITTED transaction. Assert DB trigger fires error. | Ledger immutability. |

---

### 2.4 Concurrency Testing Pattern

**Pattern**: Use `CyclicBarrier` to force threads to hit the database simultaneously.

```java
int threadCount = 10;
CyclicBarrier barrier = new CyclicBarrier(threadCount);
ExecutorService executor = Executors.newFixedThreadPool(threadCount);

List<Future<Result>> futures = IntStream.range(0, threadCount)
    .mapToObj(i -> executor.submit(() -> {
        barrier.await(); // All threads start at once
        return walletService.debit(accountId, fullBalance, "USD");
    }))
    .collect(toList());

long successes = futures.stream().filter(Result::isSuccess).count();
assertEquals(1, successes);
assertEquals(0, getBalance(accountId));
```

**What to test concurrently**: parallel debits, parallel credits, parallel hold + debit, parallel commit + void on same hold.

---

### 2.5 Financial Invariant Assertion

**Principle**: After every mutating integration test, assert the balance equation.

```sql
-- This must ALWAYS hold for every account:
SELECT
    a.posted_balance,
    COALESCE(SUM(CASE WHEN t.type = 'CREDIT' AND t.status = 'COMMITTED' THEN t.amount ELSE 0 END), 0) -
    COALESCE(SUM(CASE WHEN t.type = 'DEBIT' AND t.status = 'COMMITTED' THEN t.amount ELSE 0 END), 0) AS computed_balance
FROM accounts a
LEFT JOIN transactions t ON t.account_id = a.id
WHERE a.id = $1
GROUP BY a.posted_balance
HAVING a.posted_balance != computed_balance;
-- This query should return 0 rows. Any rows = bug.
```

Also verify: `available_balance = posted_balance - pending_debit` and `pending_debit = SUM(amount) of PENDING DEBIT holds`.

---

### 2.6 Testing Reactive Chains (RxJava3)

**Pattern**: Use `TestObserver` / `.test()` for asserting emissions.

```java
walletService.debit(accountId, amount, "USD")
    .test()
    .assertValue(txn -> txn.getType() == Type.DEBIT)
    .assertValue(txn -> txn.getAmount() == amount)
    .assertComplete()
    .assertNoErrors();
```

For error cases:
```java
walletService.debit(accountId, excessiveAmount, "USD")
    .test()
    .assertError(WalletException.class)
    .assertNotComplete();
```

---

### 2.7 Test Data Builders

**Principle**: Use builder pattern with sensible defaults to keep test code readable.

```java
AccountBuilder.anAccount()
    .withCurrency("USD")
    .withPostedBalance(10000)
    .withPendingDebit(3000)
    .build();
```

Avoid magic numbers scattered across tests. Use named constants: `long ONE_DOLLAR = 100; long FIFTY_DOLLARS = 5000;`.

---

### 2.8 Property-Based Testing

**Principle**: Use jqwik to generate random sequences of operations and assert invariants hold for any sequence.

**Properties to define for a ledger:**
1. Balance equation holds for ANY sequence of credits/debits
2. `available_balance >= -overdraft_limit` always (if overdraft allowed)
3. `available_balance >= min_balance` always (if no overdraft)
4. Replaying any operation with the same idempotency key produces the same state
5. Total money across all accounts in a closed system is constant

**Assessment**: This is medium priority. Example-based tests should come first, then property-based tests to discover edge cases.

---

### 2.9 OpenAPI Contract Testing

**Principle**: Validate API responses against the `openapi.yaml` spec in CI. Prevents schema drift between documentation and implementation.

**Tools**: `swagger-request-validator` or `openapi4j`. Assert that every endpoint's response matches the declared schema, status codes, and content types.

**Assessment**: Medium priority. The OpenAPI spec exists and is comprehensive. Adding contract validation ensures it stays in sync.

---

### 2.10 Test Coverage Thresholds

**Industry standard for financial software:**

| Threshold | Level |
|-----------|-------|
| **80% line coverage** | Minimum for fintech |
| **85-90%** | Target for critical paths (balance calculations, transaction processing) |
| **Branch coverage** | More important than line coverage for financial if/else logic |

**Tools**: JaCoCo for coverage reporting, PIT (pitest) for mutation testing to verify test quality.

**Action**: Add JaCoCo plugin to `pom.xml`, set 80% minimum threshold, fail CI on violation.

---

### Testing Gap Summary

| Gap | Severity | Effort |
|-----|----------|--------|
| Zero functional tests | **Critical** | 2-3 days |
| No balance invariant assertions | **Critical** | Part of integration tests |
| No concurrency/double-spend tests | **Critical** | Part of integration tests |
| No idempotency tests | **Critical** | Part of integration tests |
| No unit tests for domain logic | High | PARTIALLY DONE (AccountStatus + Account tests exist) |
| No test data builders | Medium | 1-2 hours |
| No coverage threshold enforcement | Medium | 1 hour |
| No OpenAPI contract tests | Medium | 2-3 hours |
| No property-based tests | Low | 1-2 days |

---

## Summary: Bug Prevention Matrix

| What could go wrong | Logging catches it | Testing catches it | How |
|---------------------|-------------------|--------------------|-----|
| Double-spend | Canonical log shows duplicate debits | Concurrency test | `CyclicBarrier` + balance assertion |
| Idempotency failure | Audit log shows duplicate transaction rows | Idempotency replay test | Same key twice, assert single effect |
| Balance corruption | Balance invariant alert | Balance equation assertion | `SUM(credits) - SUM(debits) = posted` |
| Hold stuck forever | Hold expiry WARN logs | Hold lifecycle test | Create → expire → verify released |
| Status bypass | Operation logged despite blocked status | Status enforcement test | Debit on FROZEN → assert error |
| Silent failure | ERROR log with correlation ID | Error path test | Assert specific error codes |
| PII leak | PII masking in log pipeline | N/A (operational concern) | Regex masking in logback |
| Schema drift | N/A | OpenAPI contract test | Validate response against spec |

---

## References

- [Stripe: Canonical Log Lines](https://stripe.com/blog/canonical-log-lines)
- [Brandur: Canonical Log Lines for Online Visibility](https://brandur.org/canonical-log-lines)
- [Reactiverse: Contextual Logging for Vert.x](https://reactiverse.io/reactiverse-contextual-logging/)
- [PCI DSS 4.0 Logging Requirements](https://pcidssguide.com/pci-dss-logging-requirements/)
- [TigerBeetle: Safety & Deterministic Simulation Testing](https://docs.tigerbeetle.com/concepts/safety/)
- [Martin Fowler: The Practical Test Pyramid](https://martinfowler.com/articles/practical-test-pyramid.html)
- [Stripe: Idempotency in API Design](https://stripe.com/blog/idempotency)
- [Modern Treasury: Best Practices for Maintaining a Ledger](https://www.moderntreasury.com/journal/best-practices-for-maintaining-a-ledger)
- [logstash-logback-encoder](https://github.com/logfellow/logstash-logback-encoder)
- [jqwik: Property-Based Testing for Java](https://jqwik.net/)
