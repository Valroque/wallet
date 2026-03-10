package com.wallet.integration;

import com.wallet.error.WalletException;
import com.wallet.model.Transaction;
import com.wallet.service.WalletService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BulkTransactTest extends TestBase {

    @Test
    void bulkCreditsSucceed() {
        UUID accountId = createTestAccount("USD", 0);

        var entries = List.of(
                new WalletService.BulkEntry(accountId, "c1", "bulk-1",
                        Transaction.Type.CREDIT, 1000, "USD", null),
                new WalletService.BulkEntry(accountId, "c1", "bulk-2",
                        Transaction.Type.CREDIT, 2000, "USD", null),
                new WalletService.BulkEntry(accountId, "c1", "bulk-3",
                        Transaction.Type.CREDIT, 3000, "USD", null)
        );

        var results = walletService.bulkTransact(entries).blockingGet();

        assertEquals(3, results.size());
        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(6000L, account.getPostedBalance());
        assertBalanceInvariant(accountId);
    }

    @Test
    void bulkWithFailingEntryRollsBackAll() {
        UUID accountId = createTestAccount("USD", 1000);

        var entries = List.of(
                new WalletService.BulkEntry(accountId, "c1", "bulk-ok",
                        Transaction.Type.CREDIT, 1000, "USD", null),
                new WalletService.BulkEntry(accountId, "c1", "bulk-fail",
                        Transaction.Type.DEBIT, 999999, "USD", null)
        );

        assertThrows(WalletException.class, () ->
                walletService.bulkTransact(entries).blockingGet());

        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(1000L, account.getPostedBalance(), "Balance unchanged after failed batch");
        assertBalanceInvariant(accountId);
    }

    @Test
    void bulkIdempotencyWithinBatch() {
        UUID accountId = createTestAccount("USD", 0);

        // Pre-create a transaction
        walletService.credit(accountId, "c1", "existing-txn", 1000, "USD", null).blockingGet();

        var entries = List.of(
                new WalletService.BulkEntry(accountId, "c1", "existing-txn",
                        Transaction.Type.CREDIT, 1000, "USD", null),
                new WalletService.BulkEntry(accountId, "c1", "new-txn",
                        Transaction.Type.CREDIT, 2000, "USD", null)
        );

        var results = walletService.bulkTransact(entries).blockingGet();

        assertEquals(2, results.size());
        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(3000L, account.getPostedBalance());
        assertBalanceInvariant(accountId);
    }
}
