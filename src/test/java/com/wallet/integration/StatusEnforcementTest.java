package com.wallet.integration;

import com.wallet.error.WalletException;
import com.wallet.model.AccountStatus;
import com.wallet.model.Transaction;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class StatusEnforcementTest extends TestBase {

    @Test
    void frozenAccountRejectsCredit() {
        UUID accountId = createTestAccount("USD", 10000);
        walletService.updateStatus(accountId, AccountStatus.FROZEN).blockingGet();

        var ex = assertThrows(WalletException.class, () ->
                walletService.credit(accountId, "c1", "txn-1", 5000, "USD", null).blockingGet());

        assertEquals("ACCOUNT_NOT_ACTIVE", ex.getCode().name());
        assertBalanceInvariant(accountId);
    }

    @Test
    void frozenAccountRejectsDebit() {
        UUID accountId = createTestAccount("USD", 10000);
        walletService.updateStatus(accountId, AccountStatus.FROZEN).blockingGet();

        var ex = assertThrows(WalletException.class, () ->
                walletService.debit(accountId, "c1", "txn-1", 5000, "USD", null).blockingGet());

        assertEquals("ACCOUNT_NOT_ACTIVE", ex.getCode().name());
        assertBalanceInvariant(accountId);
    }

    @Test
    void creditBlockedRejectsCredit() {
        UUID accountId = createTestAccount("USD", 10000);
        walletService.updateStatus(accountId, AccountStatus.CREDIT_BLOCKED).blockingGet();

        var ex = assertThrows(WalletException.class, () ->
                walletService.credit(accountId, "c1", "txn-1", 5000, "USD", null).blockingGet());

        assertEquals("ACCOUNT_NOT_ACTIVE", ex.getCode().name());
    }

    @Test
    void creditBlockedAllowsDebit() {
        UUID accountId = createTestAccount("USD", 10000);
        walletService.updateStatus(accountId, AccountStatus.CREDIT_BLOCKED).blockingGet();

        var txn = walletService.debit(accountId, "c1", "txn-1", 5000, "USD", null).blockingGet();

        assertEquals(5000, txn.getAmount());
        assertBalanceInvariant(accountId);
    }

    @Test
    void debitBlockedRejectsDebit() {
        UUID accountId = createTestAccount("USD", 10000);
        walletService.updateStatus(accountId, AccountStatus.DEBIT_BLOCKED).blockingGet();

        var ex = assertThrows(WalletException.class, () ->
                walletService.debit(accountId, "c1", "txn-1", 5000, "USD", null).blockingGet());

        assertEquals("ACCOUNT_NOT_ACTIVE", ex.getCode().name());
    }

    @Test
    void debitBlockedAllowsCredit() {
        UUID accountId = createTestAccount("USD", 10000);
        walletService.updateStatus(accountId, AccountStatus.DEBIT_BLOCKED).blockingGet();

        var txn = walletService.credit(accountId, "c1", "txn-1", 5000, "USD", null).blockingGet();

        assertEquals(5000, txn.getAmount());
        assertBalanceInvariant(accountId);
    }

    @Test
    void invalidStatusTransitionFails() {
        UUID accountId = createTestAccount("USD", 10000);

        var ex = assertThrows(WalletException.class, () ->
                walletService.updateStatus(accountId, AccountStatus.CLOSED).blockingGet());

        assertEquals("ACCOUNT_BALANCE_NOT_ZERO", ex.getCode().name());
    }

    @Test
    void closedToActiveFails() {
        UUID accountId = createTestAccount("USD", 0);
        walletService.updateStatus(accountId, AccountStatus.CLOSED).blockingGet();

        var ex = assertThrows(WalletException.class, () ->
                walletService.updateStatus(accountId, AccountStatus.ACTIVE).blockingGet());

        assertEquals("INVALID_STATUS_TRANSITION", ex.getCode().name());
    }

    @Test
    void closedAccountRejectsCredit() {
        UUID accountId = createTestAccount("USD", 0);
        walletService.updateStatus(accountId, AccountStatus.CLOSED).blockingGet();

        var ex = assertThrows(WalletException.class, () ->
                walletService.credit(accountId, "c1", "txn-1", 5000, "USD", null).blockingGet());

        assertEquals("ACCOUNT_NOT_ACTIVE", ex.getCode().name());
    }

    @Test
    void closedAccountRejectsDebit() {
        UUID accountId = createTestAccount("USD", 0);
        walletService.updateStatus(accountId, AccountStatus.CLOSED).blockingGet();

        var ex = assertThrows(WalletException.class, () ->
                walletService.debit(accountId, "c1", "txn-1", 1000, "USD", null).blockingGet());

        assertEquals("ACCOUNT_NOT_ACTIVE", ex.getCode().name());
    }

    @Test
    void debitBlockedRejectsDebitHold() {
        UUID accountId = createTestAccount("USD", 10000);
        walletService.updateStatus(accountId, AccountStatus.DEBIT_BLOCKED).blockingGet();

        var ex = assertThrows(WalletException.class, () ->
                walletService.createHold(accountId, "c1", "hold-1", Transaction.Type.DEBIT,
                        3000, "USD", null, null).blockingGet());

        assertEquals("ACCOUNT_NOT_ACTIVE", ex.getCode().name());
        assertBalanceInvariant(accountId);
    }
}
