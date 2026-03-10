package com.wallet.model;

import java.util.Set;
import java.util.Map;

/**
 * Lifecycle states for an account (ACTIVE, CREDIT_BLOCKED, DEBIT_BLOCKED, FROZEN, CLOSED).
 * Defines allowed state transitions and whether credits or debits are permitted in each state.
 */
public enum AccountStatus {

    ACTIVE,
    CREDIT_BLOCKED,
    DEBIT_BLOCKED,
    FROZEN,
    CLOSED;

    private static final Map<AccountStatus, Set<AccountStatus>> VALID_TRANSITIONS = Map.of(
            ACTIVE, Set.of(CREDIT_BLOCKED, DEBIT_BLOCKED, FROZEN, CLOSED),
            CREDIT_BLOCKED, Set.of(ACTIVE, FROZEN, CLOSED),
            DEBIT_BLOCKED, Set.of(ACTIVE, FROZEN, CLOSED),
            FROZEN, Set.of(ACTIVE, CLOSED),
            CLOSED, Set.of()
    );

    public boolean canTransitionTo(AccountStatus target) {
        return VALID_TRANSITIONS.getOrDefault(this, Set.of()).contains(target);
    }

    public boolean allowsCredit() {
        return this == ACTIVE || this == DEBIT_BLOCKED;
    }

    public boolean allowsDebit() {
        return this == ACTIVE || this == CREDIT_BLOCKED;
    }
}
