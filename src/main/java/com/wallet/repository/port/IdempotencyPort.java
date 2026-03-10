package com.wallet.repository.port;

import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;

import java.util.UUID;

/**
 * Port (interface) for idempotency key management: check existence, record new keys,
 * link responses, and reap expired entries. Implementations use infrastructure storage.
 */
public interface IdempotencyPort {

    Maybe<UUID> check(String clientId, String transactionId, String requestHash);

    Single<Boolean> record(String clientId, String transactionId, String requestHash);

    Completable setResponseId(String clientId, String transactionId, UUID responseId);

    Single<Integer> reapExpired(int batchSize);
}
