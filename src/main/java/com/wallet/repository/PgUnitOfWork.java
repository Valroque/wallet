package com.wallet.repository;

import com.wallet.repository.port.AccountRepositoryPort;
import com.wallet.repository.port.TransactionRepositoryPort;
import com.wallet.repository.port.UnitOfWork;
import io.reactivex.rxjava3.core.Maybe;
import java.util.function.Function;
import io.vertx.rxjava3.sqlclient.Pool;

/**
 * Postgres implementation of {@link UnitOfWork}. Uses {@code Pool.rxWithTransaction()}
 * to run a block of repository operations atomically, creating per-transaction
 * repository instances bound to the transactional connection.
 */
public class PgUnitOfWork implements UnitOfWork {

    private final Pool pool;

    public PgUnitOfWork(Pool pool) {
        this.pool = pool;
    }

    @Override
    public <T> Maybe<T> execute(Function<Repositories, Maybe<T>> work) {
        return pool.<T>rxWithTransaction(conn -> {
            PgAccountRepository accountRepo = new PgAccountRepository(conn);
            PgTransactionRepository txnRepo = new PgTransactionRepository(conn);
            Repositories repos = new PgRepositories(accountRepo, txnRepo);
            return work.apply(repos);
        });
    }

    private static class PgRepositories implements Repositories {
        private final AccountRepositoryPort accounts;
        private final TransactionRepositoryPort transactions;

        PgRepositories(AccountRepositoryPort accounts, TransactionRepositoryPort transactions) {
            this.accounts = accounts;
            this.transactions = transactions;
        }

        @Override
        public AccountRepositoryPort accounts() { return accounts; }

        @Override
        public TransactionRepositoryPort transactions() { return transactions; }
    }
}
