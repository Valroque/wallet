package com.wallet.handler;

import io.vertx.rxjava3.ext.web.RoutingContext;
import org.slf4j.MDC;

import java.util.UUID;

/**
 * Middleware that ensures every request has a correlation ID. Reads from the
 * {@code X-Correlation-ID} request header (or generates a new UUID), places it
 * in the SLF4J MDC for structured logging, and echoes it back in the response.
 */
public class CorrelationIdHandler {

    private static final String HEADER = "X-Correlation-ID";
    private static final String MDC_KEY = "correlation_id";

    public void handle(RoutingContext ctx) {
        String correlationId = ctx.request().getHeader(HEADER);
        if (correlationId == null || correlationId.isBlank()) {
            correlationId = UUID.randomUUID().toString();
        }
        MDC.put(MDC_KEY, correlationId);
        ctx.response().putHeader(HEADER, correlationId);
        ctx.put(MDC_KEY, correlationId);
        ctx.addEndHandler(v -> MDC.remove(MDC_KEY));
        ctx.next();
    }
}
