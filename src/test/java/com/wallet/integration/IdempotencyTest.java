package com.wallet.integration;

import com.wallet.error.WalletException;
import com.wallet.model.Transaction;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class IdempotencyTest extends TestBase {

    @Test
    void duplicateCreditIsIdempotent() {
        UUID accountId = createTestAccount("USD", 0);

        var first = walletService.credit(accountId, "c1", "txn-idem", 5000, "USD", null).blockingGet();
        var second = walletService.credit(accountId, "c1", "txn-idem", 5000, "USD", null).blockingGet();

        assertEquals(first.getId(), second.getId());

        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(5000L, account.getPostedBalance(), "Balance should only change once");
        assertBalanceInvariant(accountId);
    }

    @Test
    void duplicateDebitIsIdempotent() {
        UUID accountId = createTestAccount("USD", 10000);

        var first = walletService.debit(accountId, "c1", "txn-idem-d", 3000, "USD", null).blockingGet();
        var second = walletService.debit(accountId, "c1", "txn-idem-d", 3000, "USD", null).blockingGet();

        assertEquals(first.getId(), second.getId());

        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(7000L, account.getPostedBalance(), "Balance should only change once");
        assertBalanceInvariant(accountId);
    }

    @Test
    void differentTransactionIdsAreNotIdempotent() {
        UUID accountId = createTestAccount("USD", 0);

        walletService.credit(accountId, "c1", "txn-a", 5000, "USD", null).blockingGet();
        walletService.credit(accountId, "c1", "txn-b", 5000, "USD", null).blockingGet();

        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(10000L, account.getPostedBalance(), "Two distinct txns should both apply");
        assertBalanceInvariant(accountId);
    }

    @Test
    void sameTransactionIdDifferentClientIdAreNotIdempotent() {
        UUID accountId = createTestAccount("USD", 0);

        walletService.credit(accountId, "client-a", "txn-1", 5000, "USD", null).blockingGet();
        walletService.credit(accountId, "client-b", "txn-1", 5000, "USD", null).blockingGet();

        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(10000L, account.getPostedBalance());
        assertBalanceInvariant(accountId);
    }

    @Test
    void idempotencyMismatchRejectsWithDifferentParams() {
        UUID accountId = createTestAccount("USD", 0);

        // First request succeeds
        walletService.credit(accountId, "c1", "txn-mismatch", 5000, "USD", null).blockingGet();

        // Second request with same key but different amount → should fail with IDEMPOTENCY_MISMATCH
        var ex = assertThrows(WalletException.class, () ->
                walletService.credit(accountId, "c1", "txn-mismatch", 9999, "USD", null).blockingGet());

        assertEquals("IDEMPOTENCY_MISMATCH", ex.getCode().name());

        // Balance should remain from first request only
        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(5000L, account.getPostedBalance());
        assertBalanceInvariant(accountId);
    }
}
