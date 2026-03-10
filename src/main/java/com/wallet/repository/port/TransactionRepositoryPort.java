package com.wallet.repository.port;

import com.wallet.model.Transaction;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;

import java.util.List;
import java.util.UUID;

/**
 * Port (interface) defining transactional write operations on ledger transactions:
 * insert, status updates, reversal amount aggregation, and expired-hold marking.
 * Implementations receive a transactional connection via the {@link UnitOfWork} abstraction.
 */
public interface TransactionRepositoryPort {

    Single<Transaction> insert(Transaction txn);

    Maybe<Transaction> findById(UUID id);

    Maybe<Transaction> findByClientAndTxnId(String clientId, String transactionId);

    Maybe<Transaction> updateStatus(UUID id, Transaction.Status newStatus,
                                    long commitAmount, Long postedBalanceAfter);

    Single<Long> sumReversalAmounts(UUID originalTxnId);

    Maybe<Transaction> markExpired(UUID id);

    Maybe<Transaction> findByIdForUpdate(UUID id);
}
