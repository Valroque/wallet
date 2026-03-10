package com.wallet.model;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Domain model representing a wallet account. Tracks posted balance, pending debits/credits,
 * currency, status, overdraft settings, and ownership. All monetary amounts are stored as
 * {@code long} values in minor currency units (e.g. cents).
 */
public class Account {

    private final UUID id;
    private final String clientId;
    private final String currency;
    private final long postedBalance;
    private final long pendingDebit;
    private final long pendingCredit;
    private final AccountStatus status;
    private final Long maxBalance;
    private final long minBalance;
    private final boolean allowOverdraft;
    private final long overdraftLimit;
    private final long version;
    private final OffsetDateTime createdAt;
    private final OffsetDateTime updatedAt;
    private final List<AccountOwner> owners;

    public Account(UUID id, String clientId, String currency, long postedBalance,
                   long pendingDebit, long pendingCredit, AccountStatus status,
                   Long maxBalance, long minBalance, boolean allowOverdraft,
                   long overdraftLimit, long version,
                   OffsetDateTime createdAt, OffsetDateTime updatedAt) {
        this(id, clientId, currency, postedBalance, pendingDebit, pendingCredit,
                status, maxBalance, minBalance, allowOverdraft, overdraftLimit,
                version, createdAt, updatedAt, Collections.emptyList());
    }

    public Account(UUID id, String clientId, String currency, long postedBalance,
                   long pendingDebit, long pendingCredit, AccountStatus status,
                   Long maxBalance, long minBalance, boolean allowOverdraft,
                   long overdraftLimit, long version,
                   OffsetDateTime createdAt, OffsetDateTime updatedAt,
                   List<AccountOwner> owners) {
        this.id = id;
        this.clientId = clientId;
        this.currency = currency;
        this.postedBalance = postedBalance;
        this.pendingDebit = pendingDebit;
        this.pendingCredit = pendingCredit;
        this.status = status;
        this.maxBalance = maxBalance;
        this.minBalance = minBalance;
        this.allowOverdraft = allowOverdraft;
        this.overdraftLimit = overdraftLimit;
        this.version = version;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.owners = owners != null ? Collections.unmodifiableList(owners) : Collections.emptyList();
    }

    public Account withOwners(List<AccountOwner> owners) {
        return new Account(id, clientId, currency, postedBalance, pendingDebit, pendingCredit,
                status, maxBalance, minBalance, allowOverdraft, overdraftLimit,
                version, createdAt, updatedAt, owners);
    }

    public long getAvailableBalance() {
        return postedBalance - pendingDebit;
    }

    public long getEffectiveFloor() {
        if (allowOverdraft) {
            return -overdraftLimit;
        }
        return minBalance;
    }

    public JsonObject toJson() {
        JsonObject json = new JsonObject()
                .put("id", id.toString())
                .put("client_id", clientId)
                .put("currency", currency)
                .put("posted_balance", postedBalance)
                .put("pending_debit", pendingDebit)
                .put("pending_credit", pendingCredit)
                .put("available_balance", getAvailableBalance())
                .put("status", status.name())
                .put("version", version)
                .put("created_at", createdAt.toString())
                .put("updated_at", updatedAt.toString());

        // Constraints
        JsonObject constraints = new JsonObject()
                .put("min_balance", minBalance)
                .put("allow_overdraft", allowOverdraft)
                .put("overdraft_limit", overdraftLimit);
        if (maxBalance != null) {
            constraints.put("max_balance", maxBalance);
        }
        json.put("constraints", constraints);

        if (owners != null && !owners.isEmpty()) {
            JsonArray arr = new JsonArray();
            owners.forEach(o -> arr.add(o.toJson()));
            json.put("owners", arr);
        }
        return json;
    }

    public UUID getId() { return id; }
    public String getClientId() { return clientId; }
    public String getCurrency() { return currency; }
    public long getPostedBalance() { return postedBalance; }
    public long getPendingDebit() { return pendingDebit; }
    public long getPendingCredit() { return pendingCredit; }
    public AccountStatus getStatus() { return status; }
    public Long getMaxBalance() { return maxBalance; }
    public long getMinBalance() { return minBalance; }
    public boolean isAllowOverdraft() { return allowOverdraft; }
    public long getOverdraftLimit() { return overdraftLimit; }
    public long getVersion() { return version; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public OffsetDateTime getUpdatedAt() { return updatedAt; }
    public List<AccountOwner> getOwners() { return owners; }
}
