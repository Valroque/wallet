package com.wallet;

import com.wallet.error.WalletException;
import com.wallet.handler.AccountHandler;
import com.wallet.handler.AuthHandler;
import com.wallet.handler.CorrelationIdHandler;
import com.wallet.handler.RequestLogHandler;
import com.wallet.handler.TransactionHandler;
import com.wallet.repository.PgAccountRepository;
import com.wallet.repository.PgIdempotencyRepository;
import com.wallet.repository.PgTransactionRepository;
import com.wallet.repository.PgUnitOfWork;
import com.wallet.repository.port.UnitOfWork;
import com.wallet.service.IdempotencyService;
import com.wallet.service.WalletService;
import io.reactivex.rxjava3.core.Completable;
import io.vertx.core.json.JsonObject;
import io.vertx.pgclient.PgConnectOptions;
import io.vertx.rxjava3.core.AbstractVerticle;
import io.vertx.rxjava3.ext.web.Router;
import io.vertx.rxjava3.ext.web.RoutingContext;
import io.vertx.rxjava3.ext.web.handler.BodyHandler;
import io.vertx.rxjava3.pgclient.PgPool;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import io.vertx.rxjava3.sqlclient.Pool;
import io.vertx.sqlclient.PoolOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Application entry point. Bootstraps the Postgres connection pool, wires repository
 * implementations, service, and HTTP handlers, then starts the HTTP server and a
 * periodic timer for expiring stale holds.
 */
public class MainVerticle extends AbstractVerticle {

    private static final Logger log = LoggerFactory.getLogger(MainVerticle.class);

    @Override
    public Completable rxStart() {
        Pool pool = createPool();

        // Read-only repos use the pool directly (no transaction needed)
        PgAccountRepository readAccountRepo = new PgAccountRepository(pool);
        PgTransactionRepository readTxnRepo = new PgTransactionRepository(pool);

        // Unit of Work creates transactional repos per-operation
        UnitOfWork unitOfWork = new PgUnitOfWork(pool);

        IdempotencyService idempotencyService = new IdempotencyService(new PgIdempotencyRepository(pool));
        WalletService walletService = new WalletService(unitOfWork, readAccountRepo, readTxnRepo, idempotencyService);

        AccountHandler accountHandler = new AccountHandler(walletService);
        int maxBatchSize = config().getInteger("batch.max.size", 100);
        TransactionHandler txnHandler = new TransactionHandler(walletService, maxBatchSize);

        Router router = Router.router(vertx);

        // Correlation ID for every request
        CorrelationIdHandler correlationIdHandler = new CorrelationIdHandler();
        router.route().handler(correlationIdHandler::handle);

        // Request logging (canonical log line per request)
        RequestLogHandler requestLogHandler = new RequestLogHandler();
        router.route().handler(requestLogHandler::handle);

        router.route().handler(BodyHandler.create().setBodyLimit(1_048_576)); // 1MB max body

        // Health check
        router.get("/health").handler(ctx ->
                ctx.response()
                        .putHeader("content-type", "application/json")
                        .end(new JsonObject().put("status", "ok").encode()));

        // API key authentication (after health check, so /health is unauthenticated)
        String apiKeysConfig = config().getString("api.keys", "");
        if (apiKeysConfig.isBlank()) {
            log.warn("API_KEYS not configured — all endpoints are unauthenticated");
        } else {
            Set<String> apiKeys = Arrays.stream(apiKeysConfig.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .collect(Collectors.toSet());
            AuthHandler authHandler = new AuthHandler(apiKeys);
            router.route().handler(authHandler::handle);
        }

        // Account endpoints
        router.post("/accounts").handler(accountHandler::create);
        router.get("/accounts/:id").handler(accountHandler::get);
        router.patch("/accounts/:id/status").handler(accountHandler::updateStatus);
        router.patch("/accounts/:id/constraints").handler(accountHandler::updateConstraints);
        router.post("/accounts/:id/owners").handler(accountHandler::addOwner);
        router.delete("/accounts/:id/owners/:userId").handler(accountHandler::removeOwner);

        // Direct credit/debit
        router.post("/accounts/:id/credit").handler(txnHandler::credit);
        router.post("/accounts/:id/debit").handler(txnHandler::debit);

        // Hold operations
        router.post("/accounts/:id/hold").handler(txnHandler::hold);
        router.post("/transactions/:txnId/commit").handler(txnHandler::commit);
        router.post("/transactions/:txnId/void").handler(txnHandler::voidHold);

        // Reversals
        router.post("/transactions/:txnId/reverse").handler(txnHandler::reverse);

        // Bulk
        router.post("/bulk/transactions").handler(txnHandler::bulk);

        // Transaction listing
        router.get("/accounts/:id/transactions").handler(txnHandler::list);

        // Global failure handler
        router.route().failureHandler(this::handleFailure);

        // Hold expiry periodic task (every 30 seconds)
        long expiryIntervalMs = config().getLong("hold.expiry.interval.ms", 30_000L);
        vertx.setPeriodic(expiryIntervalMs, id ->
                walletService.processExpiredHolds()
                        .subscribe(
                                () -> {},
                                err -> log.warn("Hold expiry processing error: {}", err.getMessage())
                        )
        );

        // Idempotency key reaping
        long reapIntervalMs = config().getLong("idempotency.reap.interval.ms", 60_000L);
        vertx.setPeriodic(reapIntervalMs, id ->
                idempotencyService.reapExpired(1000)
                        .subscribe(
                                count -> { if (count > 0) log.info("Reaped {} expired idempotency keys", count); },
                                err -> log.warn("Idempotency key reaping error: {}", err.getMessage())
                        )
        );

        int port = config().getInteger("http.port", 8080);
        return vertx.createHttpServer()
                .requestHandler(router)
                .rxListen(port)
                .doOnSuccess(server -> log.info("Wallet server started on port {}", server.actualPort()))
                .ignoreElement();
    }

    private Pool createPool() {
        JsonObject cfg = config();
        PgConnectOptions connectOptions = new PgConnectOptions()
                .setHost(cfg.getString("pg.host", "localhost"))
                .setPort(cfg.getInteger("pg.port", 5432))
                .setDatabase(cfg.getString("pg.database", "wallet"))
                .setUser(cfg.getString("pg.user", "postgres"))
                .setPassword(cfg.getString("pg.password", "postgres"));

        PoolOptions poolOptions = new PoolOptions()
                .setMaxSize(cfg.getInteger("pg.pool.size", 32));

        return PgPool.pool(vertx, connectOptions, poolOptions);
    }

    private void handleFailure(RoutingContext ctx) {
        Throwable failure = ctx.failure();
        String correlationId = ctx.get("correlation_id");
        String timestamp = java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC).toString();

        if (failure instanceof WalletException we) {
            JsonObject body = new JsonObject()
                    .put("error", we.getMessage())
                    .put("code", we.getCode().name())
                    .put("timestamp", timestamp);
            if (correlationId != null) {
                body.put("request_id", correlationId);
            }
            ctx.response()
                    .setStatusCode(we.getHttpStatus())
                    .putHeader("content-type", "application/json")
                    .end(body.encode());
        } else {
            log.error("Unhandled error", failure);
            int statusCode = ctx.statusCode() > 0 ? ctx.statusCode() : 500;
            JsonObject body = new JsonObject()
                    .put("error", "Internal server error")
                    .put("timestamp", timestamp);
            if (correlationId != null) {
                body.put("request_id", correlationId);
            }
            ctx.response()
                    .setStatusCode(statusCode)
                    .putHeader("content-type", "application/json")
                    .end(body.encode());
        }
    }

    public static void main(String[] args) {
        io.vertx.rxjava3.core.Vertx vertx = io.vertx.rxjava3.core.Vertx.vertx();
        JsonObject config = new JsonObject()
                .put("pg.host", envOrDefault("PG_HOST", "localhost"))
                .put("pg.port", Integer.parseInt(envOrDefault("PG_PORT", "5432")))
                .put("pg.database", envOrDefault("PG_DATABASE", "wallet"))
                .put("pg.user", envOrDefault("PG_USER", "postgres"))
                .put("pg.password", envOrDefault("PG_PASSWORD", "postgres"))
                .put("pg.pool.size", Integer.parseInt(envOrDefault("PG_POOL_SIZE", "32")))
                .put("http.port", Integer.parseInt(envOrDefault("HTTP_PORT", "8080")))
                .put("batch.max.size", Integer.parseInt(envOrDefault("BATCH_MAX_SIZE", "100")))
                .put("hold.expiry.interval.ms", Long.parseLong(envOrDefault("HOLD_EXPIRY_INTERVAL_MS", "30000")))
                .put("idempotency.reap.interval.ms", Long.parseLong(envOrDefault("IDEMPOTENCY_REAP_INTERVAL_MS", "60000")))
                .put("api.keys", envOrDefault("API_KEYS", ""));

        io.vertx.core.DeploymentOptions options = new io.vertx.core.DeploymentOptions()
                .setConfig(config)
                .setInstances(Runtime.getRuntime().availableProcessors());

        vertx.deployVerticle(MainVerticle.class.getName(), options)
                .subscribe(
                        id -> log.info("Deployed {} verticle instances", Runtime.getRuntime().availableProcessors()),
                        err -> { log.error("Failed to deploy", err); System.exit(1); }
                );
    }

    private static String envOrDefault(String key, String defaultValue) {
        String val = System.getenv(key);
        return val != null ? val : defaultValue;
    }
}
