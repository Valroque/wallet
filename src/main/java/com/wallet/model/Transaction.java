package com.wallet.model;

import io.vertx.core.json.JsonObject;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Domain model representing a ledger transaction (credit, debit, hold, commit, void, or reversal).
 * Tracks status lifecycle (PENDING -> COMMITTED/VOIDED/EXPIRED), idempotency keys, and links
 * to related transactions (reversals, original holds). Terminal states are immutable.
 */
public class Transaction {

    public enum Type {
        CREDIT, DEBIT
    }

    public enum Status {
        PENDING, COMMITTED, VOIDED, EXPIRED
    }

    private final UUID id;
    private final UUID accountId;
    private final String clientId;
    private final String transactionId;
    private final Type type;
    private final Status status;
    private final long amount;
    private final String currency;
    private final Long postedBalanceAfter;
    private final UUID reversalOf;
    private final Long originalHoldAmount;
    private final OffsetDateTime expiresAt;
    private final JsonObject metadata;
    private final OffsetDateTime createdAt;
    private final OffsetDateTime updatedAt;

    public Transaction(UUID id, UUID accountId, String clientId, String transactionId,
                       Type type, Status status, long amount, String currency,
                       Long postedBalanceAfter, UUID reversalOf, Long originalHoldAmount,
                       OffsetDateTime expiresAt, JsonObject metadata,
                       OffsetDateTime createdAt, OffsetDateTime updatedAt) {
        this.id = id;
        this.accountId = accountId;
        this.clientId = clientId;
        this.transactionId = transactionId;
        this.type = type;
        this.status = status;
        this.amount = amount;
        this.currency = currency;
        this.postedBalanceAfter = postedBalanceAfter;
        this.reversalOf = reversalOf;
        this.originalHoldAmount = originalHoldAmount;
        this.expiresAt = expiresAt;
        this.metadata = metadata;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public JsonObject toJson() {
        JsonObject json = new JsonObject()
                .put("id", id.toString())
                .put("account_id", accountId.toString())
                .put("client_id", clientId)
                .put("transaction_id", transactionId)
                .put("type", type.name())
                .put("status", status.name())
                .put("amount", amount)
                .put("currency", currency)
                .put("created_at", createdAt.toString());
        if (postedBalanceAfter != null) {
            json.put("posted_balance_after", postedBalanceAfter);
        }
        if (reversalOf != null) {
            json.put("reversal_of", reversalOf.toString());
        }
        if (originalHoldAmount != null) {
            json.put("original_hold_amount", originalHoldAmount);
        }
        if (expiresAt != null) {
            json.put("expires_at", expiresAt.toString());
        }
        if (metadata != null) {
            json.put("metadata", metadata);
        }
        if (updatedAt != null) {
            json.put("updated_at", updatedAt.toString());
        }
        return json;
    }

    public UUID getId() { return id; }
    public UUID getAccountId() { return accountId; }
    public String getClientId() { return clientId; }
    public String getTransactionId() { return transactionId; }
    public Type getType() { return type; }
    public Status getStatus() { return status; }
    public long getAmount() { return amount; }
    public String getCurrency() { return currency; }
    public Long getPostedBalanceAfter() { return postedBalanceAfter; }
    public UUID getReversalOf() { return reversalOf; }
    public Long getOriginalHoldAmount() { return originalHoldAmount; }
    public OffsetDateTime getExpiresAt() { return expiresAt; }
    public JsonObject getMetadata() { return metadata; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public OffsetDateTime getUpdatedAt() { return updatedAt; }
}
