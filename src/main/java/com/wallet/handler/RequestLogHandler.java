package com.wallet.handler;

import io.vertx.rxjava3.ext.web.RoutingContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Logs a single canonical line per HTTP request with method, path, status code,
 * and response time. Runs after the response completes via an end handler.
 */
public class RequestLogHandler {

    private static final Logger log = LoggerFactory.getLogger(RequestLogHandler.class);

    public void handle(RoutingContext ctx) {
        long start = System.nanoTime();
        ctx.addEndHandler(v -> {
            long durationMs = (System.nanoTime() - start) / 1_000_000;
            int status = ctx.response().getStatusCode();
            String level = status >= 500 ? "error" : status >= 400 ? "warn" : "info";
            if ("error".equals(level)) {
                log.error("http_request method={} path={} status={} duration_ms={}",
                        ctx.request().method(), ctx.request().path(), status, durationMs);
            } else if ("warn".equals(level)) {
                log.warn("http_request method={} path={} status={} duration_ms={}",
                        ctx.request().method(), ctx.request().path(), status, durationMs);
            } else {
                log.info("http_request method={} path={} status={} duration_ms={}",
                        ctx.request().method(), ctx.request().path(), status, durationMs);
            }
        });
        ctx.next();
    }
}
