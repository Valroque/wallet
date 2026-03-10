package com.wallet.repository.port;

import com.wallet.model.Account;
import com.wallet.model.AccountOwner;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;

import java.util.List;
import java.util.UUID;

/**
 * Port (interface) for read-only account queries that run outside a transaction,
 * directly against the connection pool. Used by handlers and service for non-mutating lookups.
 */
public interface ReadOnlyAccountRepositoryPort {

    Maybe<Account> findById(UUID id);

    Single<List<AccountOwner>> findOwners(UUID accountId);
}
