package com.wallet.service;

import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class IdempotencyServiceTest {

    @Test
    void hashRequestProducesSha256Hex() {
        JsonObject params = new JsonObject()
                .put("account_id", "abc-123")
                .put("amount", 5000)
                .put("currency", "USD");

        String hash = IdempotencyService.hashRequest(params);

        assertNotNull(hash);
        assertEquals(64, hash.length(), "SHA-256 hex should be 64 characters");
        assertTrue(hash.matches("[0-9a-f]+"), "Should be lowercase hex");
    }

    @Test
    void sameInputProducesSameHash() {
        JsonObject params1 = new JsonObject()
                .put("amount", 1000)
                .put("currency", "EUR");
        JsonObject params2 = new JsonObject()
                .put("amount", 1000)
                .put("currency", "EUR");

        assertEquals(IdempotencyService.hashRequest(params1),
                IdempotencyService.hashRequest(params2));
    }

    @Test
    void differentInputProducesDifferentHash() {
        JsonObject params1 = new JsonObject()
                .put("amount", 1000)
                .put("currency", "USD");
        JsonObject params2 = new JsonObject()
                .put("amount", 2000)
                .put("currency", "USD");

        assertNotEquals(IdempotencyService.hashRequest(params1),
                IdempotencyService.hashRequest(params2));
    }

    @Test
    void emptyObjectProducesValidHash() {
        String hash = IdempotencyService.hashRequest(new JsonObject());

        assertNotNull(hash);
        assertEquals(64, hash.length());
    }
}
