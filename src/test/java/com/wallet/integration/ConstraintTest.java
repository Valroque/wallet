package com.wallet.integration;

import com.wallet.error.WalletException;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ConstraintTest extends TestBase {

    @Test
    void maxBalanceBlocksCreditBeyondLimit() {
        UUID accountId = createTestAccountWithConstraints("USD", 0,
                10000L, 0, false, 0);

        walletService.credit(accountId, "c1", "txn-1", 8000, "USD", null).blockingGet();

        var ex = assertThrows(WalletException.class, () ->
                walletService.credit(accountId, "c1", "txn-2", 5000, "USD", null).blockingGet());

        assertEquals("MAX_BALANCE_EXCEEDED", ex.getCode().name());
        assertBalanceInvariant(accountId);
    }

    @Test
    void minBalanceBlocksDebitBelowLimit() {
        UUID accountId = createTestAccountWithConstraints("USD", 10000,
                null, 2000, false, 0);

        var ex = assertThrows(WalletException.class, () ->
                walletService.debit(accountId, "c1", "txn-1", 9000, "USD", null).blockingGet());

        assertEquals("MIN_BALANCE_VIOLATED", ex.getCode().name());
        assertBalanceInvariant(accountId);
    }

    @Test
    void overdraftAllowsNegativeBalance() {
        UUID accountId = createTestAccountWithConstraints("USD", 5000,
                null, 0, true, 10000);

        var txn = walletService.debit(accountId, "c1", "txn-1", 8000, "USD", null).blockingGet();

        assertEquals(8000, txn.getAmount());
        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(-3000L, account.getPostedBalance());
        assertBalanceInvariant(accountId);
    }

    @Test
    void overdraftLimitIsEnforced() {
        UUID accountId = createTestAccountWithConstraints("USD", 5000,
                null, 0, true, 3000);

        var ex = assertThrows(WalletException.class, () ->
                walletService.debit(accountId, "c1", "txn-1", 9000, "USD", null).blockingGet());

        assertEquals("OVERDRAFT_LIMIT_EXCEEDED", ex.getCode().name());
        assertBalanceInvariant(accountId);
    }

    @Test
    void updateConstraintsWorks() {
        UUID accountId = createTestAccount("USD", 0);

        var updated = walletService.updateConstraints(accountId, 50000L, 1000, false, 0).blockingGet();

        assertEquals(50000L, updated.getMaxBalance());
        assertEquals(1000L, updated.getMinBalance());
    }

    @Test
    void updateConstraintsRejectsMaxBalanceBelowCurrentBalance() {
        UUID accountId = createTestAccount("USD", 10000);

        var ex = assertThrows(WalletException.class, () ->
                walletService.updateConstraints(accountId, 5000L, 0, false, 0).blockingGet());

        assertEquals("CONSTRAINT_CONFLICTS_WITH_BALANCE", ex.getCode().name());
    }

    @Test
    void updateConstraintsRejectsMinBalanceAboveCurrentBalance() {
        UUID accountId = createTestAccount("USD", 1000);

        var ex = assertThrows(WalletException.class, () ->
                walletService.updateConstraints(accountId, null, 5000, false, 0).blockingGet());

        assertEquals("CONSTRAINT_CONFLICTS_WITH_BALANCE", ex.getCode().name());
    }
}
