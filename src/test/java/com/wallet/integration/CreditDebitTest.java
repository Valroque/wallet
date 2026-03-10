package com.wallet.integration;

import com.wallet.error.WalletException;
import com.wallet.model.Transaction;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CreditDebitTest extends TestBase {

    @Test
    void creditIncreasesBalance() {
        UUID accountId = createTestAccount("USD", 0);

        var txn = walletService.credit(accountId, "c1", "txn-credit-1", 5000, "USD", null).blockingGet();

        assertEquals(Transaction.Type.CREDIT, txn.getType());
        assertEquals(Transaction.Status.COMMITTED, txn.getStatus());
        assertEquals(5000, txn.getAmount());
        assertEquals(5000L, txn.getPostedBalanceAfter());
        assertBalanceInvariant(accountId);
    }

    @Test
    void debitDecreasesBalance() {
        UUID accountId = createTestAccount("USD", 10000);

        var txn = walletService.debit(accountId, "c1", "txn-debit-1", 3000, "USD", null).blockingGet();

        assertEquals(Transaction.Type.DEBIT, txn.getType());
        assertEquals(Transaction.Status.COMMITTED, txn.getStatus());
        assertEquals(3000, txn.getAmount());
        assertEquals(7000L, txn.getPostedBalanceAfter());
        assertBalanceInvariant(accountId);
    }

    @Test
    void debitWithInsufficientFundsFails() {
        UUID accountId = createTestAccount("USD", 1000);

        var ex = assertThrows(WalletException.class, () ->
                walletService.debit(accountId, "c1", "txn-fail", 5000, "USD", null).blockingGet());

        assertEquals("INSUFFICIENT_FUNDS", ex.getCode().name());
        assertBalanceInvariant(accountId);
    }

    @Test
    void currencyMismatchFails() {
        UUID accountId = createTestAccount("USD", 10000);

        var ex = assertThrows(WalletException.class, () ->
                walletService.credit(accountId, "c1", "txn-eur", 5000, "EUR", null).blockingGet());

        assertEquals("CURRENCY_MISMATCH", ex.getCode().name());
        assertBalanceInvariant(accountId);
    }

    @Test
    void zeroAmountFails() {
        UUID accountId = createTestAccount("USD", 10000);

        var ex = assertThrows(WalletException.class, () ->
                walletService.credit(accountId, "c1", "txn-zero", 0, "USD", null).blockingGet());

        assertEquals("INVALID_REQUEST", ex.getCode().name());
    }

    @Test
    void negativeAmountFails() {
        UUID accountId = createTestAccount("USD", 10000);

        var ex = assertThrows(WalletException.class, () ->
                walletService.debit(accountId, "c1", "txn-neg", -100, "USD", null).blockingGet());

        assertEquals("INVALID_REQUEST", ex.getCode().name());
    }

    @Test
    void multipleCreditsAccumulate() {
        UUID accountId = createTestAccount("USD", 0);

        walletService.credit(accountId, "c1", "txn-1", 1000, "USD", null).blockingGet();
        walletService.credit(accountId, "c1", "txn-2", 2000, "USD", null).blockingGet();
        walletService.credit(accountId, "c1", "txn-3", 3000, "USD", null).blockingGet();

        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(6000L, account.getPostedBalance());
        assertBalanceInvariant(accountId);
    }

    @Test
    void creditThenDebitSequence() {
        UUID accountId = createTestAccount("USD", 0);

        walletService.credit(accountId, "c1", "credit-1", 10000, "USD", null).blockingGet();
        walletService.debit(accountId, "c1", "debit-1", 3000, "USD", null).blockingGet();
        walletService.credit(accountId, "c1", "credit-2", 1000, "USD", null).blockingGet();
        walletService.debit(accountId, "c1", "debit-2", 5000, "USD", null).blockingGet();

        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(3000L, account.getPostedBalance());
        assertBalanceInvariant(accountId);
    }

    @Test
    void nonExistentAccountFails() {
        UUID fakeId = UUID.randomUUID();

        var ex = assertThrows(WalletException.class, () ->
                walletService.credit(fakeId, "c1", "txn-1", 5000, "USD", null).blockingGet());

        assertEquals("ACCOUNT_NOT_FOUND", ex.getCode().name());
    }

    @Test
    void metadataRoundTrip() {
        UUID accountId = createTestAccount("USD", 10000);

        JsonObject metadata = new JsonObject()
                .put("merchant", "Acme Corp")
                .put("reference_id", "ref-12345")
                .put("category", "purchase");

        var txn = walletService.credit(accountId, "c1", "txn-meta", 5000, "USD", metadata).blockingGet();

        assertNotNull(txn.getMetadata());
        assertEquals("Acme Corp", txn.getMetadata().getString("merchant"));
        assertEquals("ref-12345", txn.getMetadata().getString("reference_id"));
        assertEquals("purchase", txn.getMetadata().getString("category"));
    }
}
