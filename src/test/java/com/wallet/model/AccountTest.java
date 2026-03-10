package com.wallet.model;

import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AccountTest {

    @Test
    void defaultAccountHasZeroBalances() {
        Account a = new Account(UUID.randomUUID(), "client1", "USD",
                0L, 0L, 0L, AccountStatus.ACTIVE,
                null, 0L, false, 0L, 1L,
                OffsetDateTime.now(), OffsetDateTime.now());
        assertEquals(0, a.getAvailableBalance());
        assertEquals(0, a.getPostedBalance());
        assertEquals(0, a.getPendingDebit());
        assertEquals(0, a.getPendingCredit());
    }

    @Test
    void availableBalanceSubtractsPendingDebit() {
        Account a = new Account(UUID.randomUUID(), "client1", "USD",
                1000L, 200L, 0L, AccountStatus.ACTIVE,
                null, 0L, false, 0L, 1L,
                OffsetDateTime.now(), OffsetDateTime.now());
        assertEquals(800, a.getAvailableBalance());
    }

    @Test
    void effectiveFloorWithOverdraft() {
        Account a = new Account(UUID.randomUUID(), "client1", "USD",
                0L, 0L, 0L, AccountStatus.ACTIVE,
                null, 0L, true, 5000L, 1L,
                OffsetDateTime.now(), OffsetDateTime.now());
        assertEquals(-5000L, a.getEffectiveFloor());
    }

    @Test
    void effectiveFloorWithoutOverdraft() {
        Account a = new Account(UUID.randomUUID(), "client1", "USD",
                0L, 0L, 0L, AccountStatus.ACTIVE,
                null, 100L, false, 0L, 1L,
                OffsetDateTime.now(), OffsetDateTime.now());
        assertEquals(100L, a.getEffectiveFloor());
    }
}
