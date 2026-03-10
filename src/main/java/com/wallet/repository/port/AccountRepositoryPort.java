package com.wallet.repository.port;

import com.wallet.model.Account;
import com.wallet.model.AccountOwner;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;

import java.util.List;
import java.util.UUID;

/**
 * Port (interface) defining transactional write operations on accounts: creation,
 * balance mutations (credit, debit, hold, commit, void), status/constraint updates,
 * and owner management. Implementations receive a transactional connection via the
 * {@link UnitOfWork} abstraction.
 */
public interface AccountRepositoryPort {

    Single<Account> create(String clientId, String currency, Long maxBalance, long minBalance,
                           boolean allowOverdraft, long overdraftLimit);

    Maybe<Account> findById(UUID id);

    // --- Balance operations ---

    Maybe<Account> creditBalance(UUID id, long amount, String currency);

    Maybe<Account> debitBalance(UUID id, long amount, String currency);

    Maybe<Account> holdDebit(UUID id, long amount, String currency);

    Maybe<Account> holdCredit(UUID id, long amount, String currency);

    Maybe<Account> commitDebitHold(UUID id, long commitAmount, long holdAmount);

    Maybe<Account> commitCreditHold(UUID id, long commitAmount, long holdAmount);

    Maybe<Account> voidDebitHold(UUID id, long holdAmount);

    Maybe<Account> voidCreditHold(UUID id, long holdAmount);

    // --- Status ---

    Maybe<Account> updateStatus(UUID id, String newStatus);

    // --- Constraints ---

    Maybe<Account> updateConstraints(UUID id, Long maxBalance, long minBalance,
                                     boolean allowOverdraft, long overdraftLimit);

    // --- Owner operations ---

    Single<AccountOwner> addOwner(UUID accountId, String userId, String role);

    Single<List<AccountOwner>> findOwners(UUID accountId);

    Single<Integer> countSecondaryOwners(UUID accountId);

    Completable removeOwner(UUID accountId, String userId);

    Maybe<AccountOwner> findOwner(UUID accountId, String userId);

    Maybe<Account> findByIdForUpdate(UUID id);
}
