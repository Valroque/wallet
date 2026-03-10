package com.wallet.handler;

import com.wallet.error.ErrorCode;
import com.wallet.error.WalletException;
import io.vertx.rxjava3.ext.web.RoutingContext;

import java.util.Set;

/**
 * Simple API-key authentication middleware. Validates the {@code X-API-Key} request
 * header against a configured set of allowed keys. Skipped for health-check endpoints.
 */
public class AuthHandler {

    private static final String HEADER = "X-API-Key";
    private final Set<String> validKeys;

    public AuthHandler(Set<String> validKeys) {
        this.validKeys = validKeys;
    }

    public void handle(RoutingContext ctx) {
        String apiKey = ctx.request().getHeader(HEADER);
        if (apiKey == null || !validKeys.contains(apiKey)) {
            ctx.fail(new WalletException(ErrorCode.UNAUTHORIZED));
            return;
        }
        ctx.next();
    }
}
