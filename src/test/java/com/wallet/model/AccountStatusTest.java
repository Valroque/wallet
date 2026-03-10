package com.wallet.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.*;

class AccountStatusTest {

    // --- Valid transitions ---

    @ParameterizedTest
    @CsvSource({
            "ACTIVE, CREDIT_BLOCKED",
            "ACTIVE, DEBIT_BLOCKED",
            "ACTIVE, FROZEN",
            "ACTIVE, CLOSED",
            "CREDIT_BLOCKED, ACTIVE",
            "CREDIT_BLOCKED, FROZEN",
            "CREDIT_BLOCKED, CLOSED",
            "DEBIT_BLOCKED, ACTIVE",
            "DEBIT_BLOCKED, FROZEN",
            "DEBIT_BLOCKED, CLOSED",
            "FROZEN, ACTIVE",
            "FROZEN, CLOSED"
    })
    void validTransitions(AccountStatus from, AccountStatus to) {
        assertTrue(from.canTransitionTo(to),
                from + " should be able to transition to " + to);
    }

    // --- Invalid transitions ---

    @ParameterizedTest
    @CsvSource({
            "CLOSED, ACTIVE",
            "CLOSED, FROZEN",
            "CLOSED, CREDIT_BLOCKED",
            "CLOSED, DEBIT_BLOCKED",
            "FROZEN, CREDIT_BLOCKED",
            "FROZEN, DEBIT_BLOCKED",
            "CREDIT_BLOCKED, DEBIT_BLOCKED",
            "DEBIT_BLOCKED, CREDIT_BLOCKED"
    })
    void invalidTransitions(AccountStatus from, AccountStatus to) {
        assertFalse(from.canTransitionTo(to),
                from + " should NOT be able to transition to " + to);
    }

    @Test
    void closedIsTerminal() {
        for (AccountStatus target : AccountStatus.values()) {
            assertFalse(AccountStatus.CLOSED.canTransitionTo(target),
                    "CLOSED should not transition to " + target);
        }
    }

    @Test
    void cannotTransitionToSelf() {
        for (AccountStatus status : AccountStatus.values()) {
            assertFalse(status.canTransitionTo(status),
                    status + " should not transition to itself");
        }
    }

    // --- Credit/Debit permissions ---

    @Test
    void activeAllowsBoth() {
        assertTrue(AccountStatus.ACTIVE.allowsCredit());
        assertTrue(AccountStatus.ACTIVE.allowsDebit());
    }

    @Test
    void creditBlockedDeniesCredit() {
        assertFalse(AccountStatus.CREDIT_BLOCKED.allowsCredit());
        assertTrue(AccountStatus.CREDIT_BLOCKED.allowsDebit());
    }

    @Test
    void debitBlockedDeniesDebit() {
        assertTrue(AccountStatus.DEBIT_BLOCKED.allowsCredit());
        assertFalse(AccountStatus.DEBIT_BLOCKED.allowsDebit());
    }

    @Test
    void frozenDeniesBoth() {
        assertFalse(AccountStatus.FROZEN.allowsCredit());
        assertFalse(AccountStatus.FROZEN.allowsDebit());
    }

    @Test
    void closedDeniesBoth() {
        assertFalse(AccountStatus.CLOSED.allowsCredit());
        assertFalse(AccountStatus.CLOSED.allowsDebit());
    }
}
