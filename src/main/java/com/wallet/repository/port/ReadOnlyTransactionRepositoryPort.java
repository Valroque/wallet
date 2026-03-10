package com.wallet.repository.port;

import com.wallet.model.Transaction;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;

import java.util.List;
import java.util.UUID;

/**
 * Port (interface) for read-only transaction queries (lookup by idempotency key,
 * list by account, find expired holds) that run outside a transaction against the pool.
 */
public interface ReadOnlyTransactionRepositoryPort {

    Maybe<Transaction> findById(UUID id);

    Maybe<Transaction> findByClientAndTxnId(String clientId, String transactionId);

    Single<List<Transaction>> listByAccountId(UUID accountId, int limit, int offset);

    Single<List<Transaction>> findExpiredHolds(int batchSize);
}
