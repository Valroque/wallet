package com.wallet.service;

import com.wallet.repository.port.IdempotencyPort;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.vertx.core.json.JsonObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;

/**
 * Manages idempotency keys with TTL and request parameter mismatch detection.
 * Delegates storage to {@link IdempotencyPort}. Provides SHA-256 hashing of
 * normalized request parameters for duplicate detection.
 * Keys expire after 72 hours by default.
 */
public class IdempotencyService {

    private final IdempotencyPort idempotencyRepo;

    public IdempotencyService(IdempotencyPort idempotencyRepo) {
        this.idempotencyRepo = idempotencyRepo;
    }

    public Maybe<UUID> check(String clientId, String transactionId, String requestHash) {
        return idempotencyRepo.check(clientId, transactionId, requestHash);
    }

    public Single<Boolean> record(String clientId, String transactionId, String requestHash) {
        return idempotencyRepo.record(clientId, transactionId, requestHash);
    }

    public Completable setResponseId(String clientId, String transactionId, UUID responseId) {
        return idempotencyRepo.setResponseId(clientId, transactionId, responseId);
    }

    public Single<Integer> reapExpired(int batchSize) {
        return idempotencyRepo.reapExpired(batchSize);
    }

    /**
     * Compute SHA-256 hash of normalized request parameters.
     */
    public static String hashRequest(JsonObject params) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(params.encode().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 not available", e);
        }
    }
}
