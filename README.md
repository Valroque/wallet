# Wallet

A lightweight, high-performance wallet service for managing accounts, balances, and transactions. Built for fintech platforms, marketplaces, and any application that needs reliable money management.

**License:** Apache 2.0

## Features

- **Multi-balance model** — posted, pending debit, pending credit, available balance
- **Two-phase transactions (holds)** — authorize first, capture or void later; supports partial capture and auto-expiry
- **Reversals** — full and partial refunds with remaining-amount tracking
- **Balance constraints** — configurable max balance, min balance, and overdraft limits per account
- **Idempotent APIs** — scoped by `(client_id, transaction_id)` so multiple independent clients can coexist
- **Account status lifecycle** — ACTIVE, CREDIT_BLOCKED, DEBIT_BLOCKED, FROZEN, CLOSED with enforced transition rules
- **Account ownership** — primary owner + up to 2 secondary owners per account
- **Bulk transactions** — atomic batch credit/debit (all-or-nothing)
- **Integer amounts** — stored as BIGINT in smallest currency unit (cents, paise). No floating-point.
- **10k TPS target** — non-blocking I/O with Vert.x + reactive PostgreSQL client

## Quick Start

```bash
git clone https://github.com/Valroque/wallet.git
cd wallet
docker-compose up
```

The service starts at `http://localhost:8080`. PostgreSQL is included and auto-migrated.

### Create an account

```bash
curl -X POST http://localhost:8080/accounts \
  -H "Content-Type: application/json" \
  -d '{
    "client_id": "my-app",
    "currency": "USD",
    "primary_owner": "user-123"
  }'
```

### Credit money

```bash
curl -X POST http://localhost:8080/accounts/{id}/credit \
  -H "Content-Type: application/json" \
  -d '{
    "client_id": "my-app",
    "transaction_id": "deposit-001",
    "amount": 50000,
    "currency": "USD",
    "metadata": {"source": "bank_transfer"}
  }'
```

### Place a hold and capture

```bash
# Authorize $50
curl -X POST http://localhost:8080/accounts/{id}/hold \
  -H "Content-Type: application/json" \
  -d '{
    "client_id": "my-app",
    "transaction_id": "order-auth-001",
    "type": "DEBIT",
    "amount": 5000,
    "currency": "USD",
    "expires_at": "2026-03-11T00:00:00Z"
  }'

# Capture $45 (partial)
curl -X POST http://localhost:8080/transactions/{txn_id}/commit \
  -H "Content-Type: application/json" \
  -d '{"amount": 4500}'
```

### Reverse a transaction

```bash
curl -X POST http://localhost:8080/transactions/{txn_id}/reverse \
  -H "Content-Type: application/json" \
  -d '{
    "client_id": "my-app",
    "transaction_id": "refund-001",
    "amount": 3000
  }'
```

## API Reference

| Method | Endpoint | Description |
|---|---|---|
| POST | `/accounts` | Create account with owners and constraints |
| GET | `/accounts/:id` | Get account (balances, owners, constraints) |
| PATCH | `/accounts/:id/status` | Update status (ACTIVE, FROZEN, CLOSED, ...) |
| PATCH | `/accounts/:id/constraints` | Update balance constraints |
| POST | `/accounts/:id/owners` | Add secondary owner |
| DELETE | `/accounts/:id/owners/:userId` | Remove secondary owner |
| POST | `/accounts/:id/credit` | Direct credit |
| POST | `/accounts/:id/debit` | Direct debit |
| POST | `/accounts/:id/hold` | Place hold (debit or credit) |
| POST | `/transactions/:txnId/commit` | Commit hold (full or partial) |
| POST | `/transactions/:txnId/void` | Void hold |
| POST | `/transactions/:txnId/reverse` | Reverse transaction (full or partial) |
| POST | `/bulk/transactions` | Batch credit/debit (atomic) |
| GET | `/accounts/:id/transactions` | List transactions (paginated) |
| GET | `/health` | Health check |

Full OpenAPI spec: [`openapi.yaml`](openapi.yaml)

## Balance Model

Each account tracks four balance values:

| Balance | Description |
|---|---|
| `posted_balance` | Settled funds |
| `pending_debit` | Reserved by active debit holds |
| `pending_credit` | Incoming but unsettled credit holds |
| `available_balance` | `posted_balance - pending_debit` (what you can spend) |

Direct credits/debits modify `posted_balance` immediately. Holds modify pending columns. On commit, funds move from pending to posted.

## Hold Lifecycle

```
PENDING ──→ COMMITTED  (funds move, hold released)
        ──→ VOIDED     (hold released, no funds move)
        ──→ EXPIRED    (auto-void after expires_at)
```

Partial capture: commit less than the hold amount. The full hold is released; the difference returns to available balance.

## Configuration

All configuration via environment variables:

| Variable | Default | Description |
|---|---|---|
| `PG_HOST` | `localhost` | PostgreSQL host |
| `PG_PORT` | `5432` | PostgreSQL port |
| `PG_DATABASE` | `wallet` | Database name |
| `PG_USER` | `postgres` | Database user |
| `PG_PASSWORD` | `postgres` | Database password |
| `PG_POOL_SIZE` | `32` | Connection pool size |
| `HTTP_PORT` | `8080` | HTTP server port |
| `BATCH_MAX_SIZE` | `100` | Max entries per bulk request |
| `HOLD_EXPIRY_INTERVAL_MS` | `30000` | Hold expiry check interval (ms) |

## Tech Stack

- **Java 17** + **Vert.x 4** + **RxJava3** — non-blocking, event-driven
- **PostgreSQL** — ACID transactions, the source of truth
- **Reactive PG client** — no JDBC, no thread-per-connection
- **Fat JAR** — single artifact, easy to deploy

## Running Without Docker

```bash
# 1. Create PostgreSQL database and run migration
createdb wallet
psql -d wallet -f src/main/resources/db/migration.sql

# 2. Build
mvn package -DskipTests

# 3. Run
java -jar target/wallet-1.0.0.jar
```

## Authentication & Multi-Tenancy

This service does **not** include authentication or authorization middleware. The `client_id` field in requests is self-declared by the caller.

**This is by design.** The wallet service is intended to run as an internal backend component behind your own API gateway or authentication layer. Your gateway should:

1. Authenticate the caller (API key, OAuth token, mTLS, etc.)
2. Inject a trusted `client_id` header or rewrite the request body
3. Optionally enforce tenant isolation (e.g., ensure a client can only access its own accounts)

Account lookups (`GET /accounts/:id`, `GET /accounts/:id/transactions`) and transaction operations (`commit`, `void`, `reverse`) do not filter by `client_id` — any authenticated caller with the UUID can access any account. If you need tenant isolation, enforce it at the gateway or add a middleware that scopes queries by the authenticated client.

## Design Decisions

| Decision | Rationale |
|---|---|
| **No double-entry** | Avoids hot-account contention at scale. Accounting views derived async from the transaction log. |
| **Integer amounts** | BIGINT in smallest unit. No floating-point errors. |
| **Single-entry with metadata** | Each transaction carries `metadata` (JSONB) for source, reference, and context. |
| **Idempotency by (client_id, txn_id)** | Multiple clients can use the same transaction_id independently. DB-enforced. |
| **Status in UPDATE WHERE** | Single query on success. Follow-up SELECT only on failure for precise error codes. |

## License

Apache 2.0 — see [LICENSE](LICENSE).
