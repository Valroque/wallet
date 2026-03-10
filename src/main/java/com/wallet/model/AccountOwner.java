package com.wallet.model;

import io.vertx.core.json.JsonObject;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Domain model representing an owner (primary or secondary) of an account.
 * Each account has exactly one primary owner and up to two secondary owners.
 */
public class AccountOwner {

    public enum Role {
        PRIMARY, SECONDARY
    }

    private final UUID accountId;
    private final String userId;
    private final Role role;
    private final OffsetDateTime createdAt;

    public AccountOwner(UUID accountId, String userId, Role role, OffsetDateTime createdAt) {
        this.accountId = accountId;
        this.userId = userId;
        this.role = role;
        this.createdAt = createdAt;
    }

    public JsonObject toJson() {
        JsonObject json = new JsonObject()
                .put("user_id", userId)
                .put("role", role.name())
                .put("created_at", createdAt != null ? createdAt.toString() : null);
        return json;
    }

    public UUID getAccountId() { return accountId; }
    public String getUserId() { return userId; }
    public Role getRole() { return role; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
}
