package com.wallet.integration;

import com.wallet.error.WalletException;
import com.wallet.model.Transaction;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ReversalTest extends TestBase {

    @Test
    void fullReversalOfCredit() {
        UUID accountId = createTestAccount("USD", 0);
        var credit = walletService.credit(accountId, "c1", "txn-credit", 5000, "USD", null).blockingGet();

        var reversal = walletService.reverse(credit.getId(), "c1", "txn-rev-1", null, null).blockingGet();

        assertEquals(Transaction.Type.DEBIT, reversal.getType(), "Reversal of credit should be debit");
        assertEquals(5000, reversal.getAmount());
        assertEquals(credit.getId(), reversal.getReversalOf());

        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(0L, account.getPostedBalance());
        assertBalanceInvariant(accountId);
    }

    @Test
    void fullReversalOfDebit() {
        UUID accountId = createTestAccount("USD", 10000);
        var debit = walletService.debit(accountId, "c1", "txn-debit", 3000, "USD", null).blockingGet();

        var reversal = walletService.reverse(debit.getId(), "c1", "txn-rev-d", null, null).blockingGet();

        assertEquals(Transaction.Type.CREDIT, reversal.getType(), "Reversal of debit should be credit");
        assertEquals(3000, reversal.getAmount());

        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(10000L, account.getPostedBalance());
        assertBalanceInvariant(accountId);
    }

    @Test
    void partialReversal() {
        UUID accountId = createTestAccount("USD", 0);
        var credit = walletService.credit(accountId, "c1", "txn-credit", 10000, "USD", null).blockingGet();

        var rev1 = walletService.reverse(credit.getId(), "c1", "rev-1", 3000L, null).blockingGet();
        assertEquals(3000, rev1.getAmount());

        var rev2 = walletService.reverse(credit.getId(), "c1", "rev-2", 2000L, null).blockingGet();
        assertEquals(2000, rev2.getAmount());

        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(5000L, account.getPostedBalance());
        assertBalanceInvariant(accountId);
    }

    @Test
    void reversalExceedsOriginalFails() {
        UUID accountId = createTestAccount("USD", 0);
        var credit = walletService.credit(accountId, "c1", "txn-credit", 5000, "USD", null).blockingGet();

        walletService.reverse(credit.getId(), "c1", "rev-1", 3000L, null).blockingGet();

        var ex = assertThrows(WalletException.class, () ->
                walletService.reverse(credit.getId(), "c1", "rev-2", 5000L, null).blockingGet());

        assertEquals("REVERSAL_EXCEEDS_ORIGINAL", ex.getCode().name());
        assertBalanceInvariant(accountId);
    }

    @Test
    void cannotReverseAReversal() {
        UUID accountId = createTestAccount("USD", 0);
        var credit = walletService.credit(accountId, "c1", "txn-credit", 5000, "USD", null).blockingGet();
        var reversal = walletService.reverse(credit.getId(), "c1", "rev-1", null, null).blockingGet();

        var ex = assertThrows(WalletException.class, () ->
                walletService.reverse(reversal.getId(), "c1", "rev-rev", null, null).blockingGet());

        assertEquals("CANNOT_REVERSE_REVERSAL", ex.getCode().name());
    }

    @Test
    void cannotReversePendingTransaction() {
        UUID accountId = createTestAccount("USD", 10000);
        var hold = walletService.createHold(accountId, "c1", "hold-1",
                Transaction.Type.DEBIT, 3000, "USD", null, null).blockingGet();

        var ex = assertThrows(WalletException.class, () ->
                walletService.reverse(hold.getId(), "c1", "rev-1", null, null).blockingGet());

        assertEquals("CANNOT_REVERSE_PENDING", ex.getCode().name());
    }
}
