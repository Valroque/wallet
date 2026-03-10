package com.wallet.repository.port;

import io.reactivex.rxjava3.core.Maybe;

import java.util.function.Function;

/**
 * Abstraction for managing transactional boundaries. Callers invoke
 * {@code execute(repos -> ...)} to run a set of repository operations atomically
 * within a single database transaction. The UnitOfWork binds a transactional
 * connection to repository instances via constructor injection.
 *
 * Returns {@code Maybe<T>}: the caller decides what "empty" means (convert to
 * error via {@code switchIfEmpty}, or handle as a valid outcome).
 */
public interface UnitOfWork {

    <T> Maybe<T> execute(Function<Repositories, Maybe<T>> work);

    interface Repositories {
        AccountRepositoryPort accounts();
        TransactionRepositoryPort transactions();
    }
}
