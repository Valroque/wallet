package com.wallet.integration;

import com.wallet.error.WalletException;
import com.wallet.model.AccountOwner;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class OwnerTest extends TestBase {

    @Test
    void accountHasPrimaryOwner() {
        UUID accountId = createTestAccount("USD", 0);

        var account = walletService.getAccount(accountId).blockingGet();

        assertEquals(1, account.getOwners().size());
        assertEquals(AccountOwner.Role.PRIMARY, account.getOwners().get(0).getRole());
        assertEquals("primary-user", account.getOwners().get(0).getUserId());
    }

    @Test
    void addSecondaryOwner() {
        UUID accountId = createTestAccount("USD", 0);

        walletService.addSecondaryOwner(accountId, "secondary-1").blockingGet();

        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(2, account.getOwners().size());
    }

    @Test
    void maxTwoSecondaryOwners() {
        UUID accountId = createTestAccount("USD", 0);

        walletService.addSecondaryOwner(accountId, "secondary-1").blockingGet();
        walletService.addSecondaryOwner(accountId, "secondary-2").blockingGet();

        var ex = assertThrows(WalletException.class, () ->
                walletService.addSecondaryOwner(accountId, "secondary-3").blockingGet());

        assertEquals("OWNER_LIMIT_EXCEEDED", ex.getCode().name());
    }

    @Test
    void createAccountWithSecondaryOwners() {
        var account = walletService.createAccount("test-client", "USD", "primary-user",
                List.of("sec-1", "sec-2"), null, 0, false, 0).blockingGet();

        assertEquals(3, account.getOwners().size());
    }

    @Test
    void createAccountWithTooManySecondaryOwnersFails() {
        var ex = assertThrows(WalletException.class, () ->
                walletService.createAccount("test-client", "USD", "primary-user",
                        List.of("sec-1", "sec-2", "sec-3"), null, 0, false, 0).blockingGet());

        assertEquals("OWNER_LIMIT_EXCEEDED", ex.getCode().name());
    }

    @Test
    void removeSecondaryOwner() {
        UUID accountId = createTestAccount("USD", 0);
        walletService.addSecondaryOwner(accountId, "secondary-1").blockingGet();

        walletService.removeSecondaryOwner(accountId, "secondary-1").blockingAwait();

        var account = walletService.getAccount(accountId).blockingGet();
        assertEquals(1, account.getOwners().size());
    }

    @Test
    void cannotRemovePrimaryOwner() {
        UUID accountId = createTestAccount("USD", 0);

        var ex = assertThrows(WalletException.class, () ->
                walletService.removeSecondaryOwner(accountId, "primary-user").blockingAwait());

        assertEquals("CANNOT_REMOVE_PRIMARY_OWNER", ex.getCode().name());
    }

    @Test
    void removeNonExistentOwnerFails() {
        UUID accountId = createTestAccount("USD", 0);

        var ex = assertThrows(WalletException.class, () ->
                walletService.removeSecondaryOwner(accountId, "ghost-user").blockingAwait());

        assertEquals("OWNER_NOT_FOUND", ex.getCode().name());
    }
}
