package com.wallet.integration;

import com.wallet.error.WalletException;
import com.wallet.model.Transaction;
import com.wallet.model.Transaction.Status;
import com.wallet.model.Transaction.Type;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class HoldLifecycleTest extends TestBase {

    @Test
    void debitHoldReducesAvailableBalance() {
        UUID accountId = createTestAccount("USD", 10000);

        var hold = walletService.createHold(accountId, "c1", "hold-1", Type.DEBIT,
                3000, "USD", null, null).blockingGet();

        assertEquals(Status.PENDING, hold.getStatus());
        assertEquals(3000, hold.getAmount());

        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(10000L, account.getPostedBalance(), "Posted balance unchanged during hold");
        assertEquals(3000L, account.getPendingDebit());
        assertEquals(7000L, account.getPostedBalance() - account.getPendingDebit(),
                "Available balance reduced by hold");
    }

    @Test
    void commitDebitHoldFullAmount() {
        UUID accountId = createTestAccount("USD", 10000);

        var hold = walletService.createHold(accountId, "c1", "hold-1", Type.DEBIT,
                3000, "USD", null, null).blockingGet();

        var committed = walletService.commitHold(hold.getId(), null).blockingGet();

        assertEquals(Status.COMMITTED, committed.getStatus());
        assertEquals(3000, committed.getAmount());

        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(7000L, account.getPostedBalance());
        assertEquals(0L, account.getPendingDebit());
        assertBalanceInvariant(accountId);
    }

    @Test
    void commitDebitHoldPartialAmount() {
        UUID accountId = createTestAccount("USD", 10000);

        var hold = walletService.createHold(accountId, "c1", "hold-1", Type.DEBIT,
                5000, "USD", null, null).blockingGet();

        var committed = walletService.commitHold(hold.getId(), 2000L).blockingGet();

        assertEquals(Status.COMMITTED, committed.getStatus());
        assertEquals(2000, committed.getAmount());

        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(8000L, account.getPostedBalance());
        assertEquals(0L, account.getPendingDebit());
        assertBalanceInvariant(accountId);
    }

    @Test
    void commitExceedsHoldAmountFails() {
        UUID accountId = createTestAccount("USD", 10000);

        var hold = walletService.createHold(accountId, "c1", "hold-1", Type.DEBIT,
                3000, "USD", null, null).blockingGet();

        var ex = assertThrows(WalletException.class, () ->
                walletService.commitHold(hold.getId(), 5000L).blockingGet());

        assertEquals("COMMIT_EXCEEDS_HOLD", ex.getCode().name());
    }

    @Test
    void voidDebitHoldRestoresAvailableBalance() {
        UUID accountId = createTestAccount("USD", 10000);

        var hold = walletService.createHold(accountId, "c1", "hold-1", Type.DEBIT,
                3000, "USD", null, null).blockingGet();

        var voided = walletService.voidHold(hold.getId()).blockingGet();

        assertEquals(Status.VOIDED, voided.getStatus());

        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(10000L, account.getPostedBalance(), "Balance fully restored after void");
        assertEquals(0L, account.getPendingDebit());
        assertBalanceInvariant(accountId);
    }

    @Test
    void creditHoldLifecycle() {
        UUID accountId = createTestAccount("USD", 0);

        var hold = walletService.createHold(accountId, "c1", "hold-c1", Type.CREDIT,
                5000, "USD", null, null).blockingGet();

        assertEquals(Status.PENDING, hold.getStatus());

        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(5000L, account.getPendingCredit());
        assertEquals(0L, account.getPostedBalance());

        var committed = walletService.commitHold(hold.getId(), null).blockingGet();
        assertEquals(Status.COMMITTED, committed.getStatus());

        account = walletService.getAccount(accountId).blockingGet();
        assertEquals(5000L, account.getPostedBalance());
        assertEquals(0L, account.getPendingCredit());
        assertBalanceInvariant(accountId);
    }

    @Test
    void holdWithExpiredTimeFails() {
        UUID accountId = createTestAccount("USD", 10000);
        OffsetDateTime pastTime = OffsetDateTime.now().minusHours(1);

        var hold = walletService.createHold(accountId, "c1", "hold-exp", Type.DEBIT,
                3000, "USD", pastTime, null).blockingGet();

        var ex = assertThrows(WalletException.class, () ->
                walletService.commitHold(hold.getId(), null).blockingGet());

        assertEquals("HOLD_EXPIRED", ex.getCode().name());
    }

    @Test
    void commitAlreadyCommittedHoldFails() {
        UUID accountId = createTestAccount("USD", 10000);

        var hold = walletService.createHold(accountId, "c1", "hold-1", Type.DEBIT,
                3000, "USD", null, null).blockingGet();
        walletService.commitHold(hold.getId(), null).blockingGet();

        var ex = assertThrows(WalletException.class, () ->
                walletService.commitHold(hold.getId(), null).blockingGet());

        assertEquals("HOLD_NOT_PENDING", ex.getCode().name());
    }

    @Test
    void voidAlreadyVoidedHoldFails() {
        UUID accountId = createTestAccount("USD", 10000);

        var hold = walletService.createHold(accountId, "c1", "hold-1", Type.DEBIT,
                3000, "USD", null, null).blockingGet();
        walletService.voidHold(hold.getId()).blockingGet();

        var ex = assertThrows(WalletException.class, () ->
                walletService.voidHold(hold.getId()).blockingGet());

        assertEquals("HOLD_NOT_PENDING", ex.getCode().name());
    }

    @Test
    void commitHoldWithZeroAmountFails() {
        UUID accountId = createTestAccount("USD", 10000);

        var hold = walletService.createHold(accountId, "c1", "hold-1", Type.DEBIT,
                3000, "USD", null, null).blockingGet();

        var ex = assertThrows(WalletException.class, () ->
                walletService.commitHold(hold.getId(), 0L).blockingGet());

        assertEquals("INVALID_REQUEST", ex.getCode().name());
    }
}
