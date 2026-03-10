# API Quickstart

Start the service and database:

```bash
docker-compose up --build
```

The seed data creates 6 accounts. Key UUIDs for testing:

| Account | Currency | Status | Balance | Notes |
|---------|----------|--------|---------|-------|
| `a0..001` | USD | ACTIVE | $100.00 | Has txn history, 1 owner |
| `a0..002` | EUR | ACTIVE | €50.00 | Overdraft, 3 owners, pending €30 hold |
| `a0..003` | USD | CREDIT_BLOCKED | $75.00 | Can debit, not credit |
| `a0..004` | USD | DEBIT_BLOCKED | $25.00 | Can credit, not debit |
| `a0..005` | USD | FROZEN | $0.00 | No operations allowed |
| `a0..006` | USD | CLOSED | $0.00 | Terminal state |

Full UUID format: `a0000000-0000-0000-0000-00000000000X` (replace X with account number).

---

## Health Check

```bash
curl http://localhost:8080/health
```

## Create Account

```bash
curl -X POST http://localhost:8080/accounts \
  -H 'Content-Type: application/json' \
  -d '{
    "client_id": "my-app",
    "currency": "USD",
    "primary_owner": "user-1",
    "secondary_owners": ["user-2"],
    "max_balance": 1000000,
    "min_balance": 0,
    "allow_overdraft": false
  }'
```

## Get Account

```bash
curl http://localhost:8080/accounts/a0000000-0000-0000-0000-000000000001
```

## Credit (add funds)

```bash
curl -X POST http://localhost:8080/accounts/a0000000-0000-0000-0000-000000000001/credit \
  -H 'Content-Type: application/json' \
  -d '{
    "client_id": "demo-client",
    "transaction_id": "credit-001",
    "amount": 5000,
    "currency": "USD",
    "metadata": {"source": "bank_transfer"}
  }'
```

## Debit (withdraw funds)

```bash
curl -X POST http://localhost:8080/accounts/a0000000-0000-0000-0000-000000000001/debit \
  -H 'Content-Type: application/json' \
  -d '{
    "client_id": "demo-client",
    "transaction_id": "debit-001",
    "amount": 2000,
    "currency": "USD"
  }'
```

## Create Hold (authorize without capturing)

```bash
curl -X POST http://localhost:8080/accounts/a0000000-0000-0000-0000-000000000001/hold \
  -H 'Content-Type: application/json' \
  -d '{
    "client_id": "demo-client",
    "transaction_id": "hold-001",
    "type": "DEBIT",
    "amount": 3000,
    "currency": "USD",
    "expires_at": "2026-12-31T23:59:59Z"
  }'
```

Save the returned transaction `id` for commit/void.

## Commit Hold (capture)

```bash
# Full commit (use hold amount)
curl -X POST http://localhost:8080/transactions/{hold_id}/commit

# Partial commit
curl -X POST http://localhost:8080/transactions/{hold_id}/commit \
  -H 'Content-Type: application/json' \
  -d '{"amount": 1500}'
```

## Void Hold (release without capturing)

```bash
curl -X POST http://localhost:8080/transactions/{hold_id}/void
```

## Commit the Seeded EUR Hold

```bash
curl -X POST http://localhost:8080/transactions/t0000000-0000-0000-0000-000000000011/commit
```

## Reverse a Transaction

```bash
# Full reversal of a committed credit
curl -X POST http://localhost:8080/transactions/t0000000-0000-0000-0000-000000000001/reverse \
  -H 'Content-Type: application/json' \
  -d '{
    "client_id": "demo-client",
    "transaction_id": "reverse-001"
  }'

# Partial reversal
curl -X POST http://localhost:8080/transactions/t0000000-0000-0000-0000-000000000001/reverse \
  -H 'Content-Type: application/json' \
  -d '{
    "client_id": "demo-client",
    "transaction_id": "reverse-partial-001",
    "amount": 5000
  }'
```

## Bulk Transactions

```bash
curl -X POST http://localhost:8080/bulk/transactions \
  -H 'Content-Type: application/json' \
  -d '{
    "entries": [
      {
        "account_id": "a0000000-0000-0000-0000-000000000001",
        "client_id": "demo-client",
        "transaction_id": "bulk-1",
        "type": "CREDIT",
        "amount": 1000,
        "currency": "USD"
      },
      {
        "account_id": "a0000000-0000-0000-0000-000000000001",
        "client_id": "demo-client",
        "transaction_id": "bulk-2",
        "type": "DEBIT",
        "amount": 500,
        "currency": "USD"
      }
    ]
  }'
```

## List Transactions

```bash
curl "http://localhost:8080/accounts/a0000000-0000-0000-0000-000000000001/transactions?limit=10&offset=0"
```

## Update Account Status

```bash
curl -X PATCH http://localhost:8080/accounts/a0000000-0000-0000-0000-000000000001/status \
  -H 'Content-Type: application/json' \
  -d '{"status": "FROZEN"}'
```

## Update Constraints

```bash
curl -X PATCH http://localhost:8080/accounts/a0000000-0000-0000-0000-000000000001/constraints \
  -H 'Content-Type: application/json' \
  -d '{
    "max_balance": 500000,
    "min_balance": 1000,
    "allow_overdraft": true,
    "overdraft_limit": 5000
  }'
```

## Add Secondary Owner

```bash
curl -X POST http://localhost:8080/accounts/a0000000-0000-0000-0000-000000000001/owners \
  -H 'Content-Type: application/json' \
  -d '{"user_id": "user-dave"}'
```

## Remove Secondary Owner

```bash
curl -X DELETE http://localhost:8080/accounts/a0000000-0000-0000-0000-000000000001/owners/user-dave
```

---

## Error Cases to Try

```bash
# Insufficient funds
curl -X POST http://localhost:8080/accounts/a0000000-0000-0000-0000-000000000001/debit \
  -H 'Content-Type: application/json' \
  -d '{"client_id":"demo-client","transaction_id":"fail-1","amount":9999999,"currency":"USD"}'

# Currency mismatch (USD to EUR account)
curl -X POST http://localhost:8080/accounts/a0000000-0000-0000-0000-000000000002/credit \
  -H 'Content-Type: application/json' \
  -d '{"client_id":"demo-client","transaction_id":"fail-2","amount":100,"currency":"USD"}'

# Credit to CREDIT_BLOCKED account
curl -X POST http://localhost:8080/accounts/a0000000-0000-0000-0000-000000000003/credit \
  -H 'Content-Type: application/json' \
  -d '{"client_id":"demo-client","transaction_id":"fail-3","amount":100,"currency":"USD"}'

# Debit from FROZEN account
curl -X POST http://localhost:8080/accounts/a0000000-0000-0000-0000-000000000005/debit \
  -H 'Content-Type: application/json' \
  -d '{"client_id":"demo-client","transaction_id":"fail-4","amount":100,"currency":"USD"}'

# Idempotency: repeat same credit (returns existing, no double-credit)
curl -X POST http://localhost:8080/accounts/a0000000-0000-0000-0000-000000000001/credit \
  -H 'Content-Type: application/json' \
  -d '{"client_id":"demo-client","transaction_id":"credit-001","amount":5000,"currency":"USD"}'
```

---

## Idempotency and Request Mismatch Detection

Every mutating transaction endpoint (credit, debit, hold, reverse) requires a `client_id` + `transaction_id` pair. This pair serves as the **idempotency key** — repeating the same request returns the original result without double-processing.

The service also computes a SHA-256 hash of the request parameters and stores it alongside the idempotency key. If a subsequent request reuses the same `client_id` + `transaction_id` but sends **different parameters**, the API returns an `IDEMPOTENCY_MISMATCH` error instead of silently returning the cached result.

### Why this matters

**Bug in retry logic mutates the amount.** A client sends a $50 debit, gets a network timeout, and retries. But a bug in the retry code recalculates the amount and sends $75 instead. Without mismatch detection, the API would return the original $50 result, and the client would believe it charged $75. The customer sees the wrong amount, or the merchant's books don't reconcile. With mismatch detection, the retry fails immediately with a clear error.

**Key-generation collision.** A client's UUID generator has a bug that produces duplicate keys across logically distinct operations. Without mismatch detection, the second operation silently gets the first operation's result — a $20 refund returns a $100 charge response. With mismatch detection, the collision is surfaced immediately.

**Stale retry from a queue.** A payment request fails and is placed on a retry queue. Meanwhile, the original request actually succeeded (the timeout was on the response, not the request). An operator manually corrects the amount and re-enqueues. The retry arrives with the old idempotency key but the corrected amount. Mismatch detection prevents the silent discard of the corrected amount.

### Industry precedent

This pattern is standard across payment APIs. Stripe [added parameter mismatch detection in 2015](https://docs.stripe.com/changelog/2015-09-03/reuse-idempotency-tokens-alter-error) after discovering that silent mismatches caused real-world misuse. Square returns `IDEMPOTENCY_KEY_REUSED` for the same scenario. The [IETF Idempotency-Key RFC draft](https://datatracker.ietf.org/doc/draft-ietf-httpapi-idempotency-key-header/) formalizes this as an "idempotency fingerprint."

### Example

```bash
# First request — succeeds
curl -X POST http://localhost:8080/accounts/{id}/credit \
  -H 'Content-Type: application/json' \
  -d '{"client_id":"my-app","transaction_id":"txn-001","amount":5000,"currency":"USD"}'

# Identical retry — returns cached result (idempotent)
curl -X POST http://localhost:8080/accounts/{id}/credit \
  -H 'Content-Type: application/json' \
  -d '{"client_id":"my-app","transaction_id":"txn-001","amount":5000,"currency":"USD"}'

# Same key, different amount — returns IDEMPOTENCY_MISMATCH error
curl -X POST http://localhost:8080/accounts/{id}/credit \
  -H 'Content-Type: application/json' \
  -d '{"client_id":"my-app","transaction_id":"txn-001","amount":7500,"currency":"USD"}'
```

---

## Notes

- All amounts are in **minor currency units** (cents). `5000` = $50.00.
- `client_id` + `transaction_id` is the idempotency key. Same pair = same result.
- Hold expiry runs every 30 seconds automatically.
- Reversal `transaction_id` must be unique (it's a new transaction in the ledger).
