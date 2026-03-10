package com.wallet.integration;

import com.wallet.repository.PgAccountRepository;
import com.wallet.repository.PgIdempotencyRepository;
import com.wallet.repository.PgTransactionRepository;
import com.wallet.repository.PgUnitOfWork;
import com.wallet.repository.port.UnitOfWork;
import com.wallet.service.IdempotencyService;
import com.wallet.service.WalletService;
import io.vertx.pgclient.PgConnectOptions;
import io.vertx.rxjava3.core.Vertx;
import io.vertx.rxjava3.pgclient.PgPool;
import io.vertx.rxjava3.sqlclient.Pool;
import io.vertx.rxjava3.sqlclient.Row;
import io.vertx.rxjava3.sqlclient.RowSet;
import io.vertx.rxjava3.sqlclient.Tuple;
import io.vertx.sqlclient.PoolOptions;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

abstract class TestBase {

    static PostgreSQLContainer<?> postgres;
    static Pool pool;
    static Vertx vertx;
    static WalletService walletService;

    @BeforeAll
    static void startContainer() throws IOException {
        assumeTrue(DockerClientFactory.instance().isDockerAvailable(),
                "Docker is not available — skipping integration tests");

        postgres = new PostgreSQLContainer<>("postgres:16-alpine")
                .withDatabaseName("wallet_test")
                .withUsername("test")
                .withPassword("test");
        postgres.start();

        vertx = Vertx.vertx();

        PgConnectOptions connectOptions = new PgConnectOptions()
                .setHost(postgres.getHost())
                .setPort(postgres.getFirstMappedPort())
                .setDatabase("wallet_test")
                .setUser("test")
                .setPassword("test");

        pool = PgPool.pool(vertx, connectOptions, new PoolOptions().setMaxSize(8));

        // Run migration
        String migration = Files.readString(Path.of("src/main/resources/db/migration.sql"));
        pool.query(migration).rxExecute().blockingGet();

        // Wire up service
        PgAccountRepository readAccountRepo = new PgAccountRepository(pool);
        PgTransactionRepository readTxnRepo = new PgTransactionRepository(pool);
        UnitOfWork unitOfWork = new PgUnitOfWork(pool);
        IdempotencyService idempotencyService = new IdempotencyService(new PgIdempotencyRepository(pool));
        walletService = new WalletService(unitOfWork, readAccountRepo, readTxnRepo, idempotencyService);
    }

    @AfterAll
    static void stopContainer() {
        if (pool != null) pool.close();
        if (vertx != null) vertx.close().blockingAwait();
        if (postgres != null) postgres.stop();
    }

    @AfterEach
    void truncateTables() {
        if (pool != null) {
            pool.query("TRUNCATE transactions, account_owners, idempotency_keys, accounts CASCADE").rxExecute().blockingGet();
        }
    }

    // ==================== Test Helpers ====================

    protected UUID createTestAccount(String currency, long initialBalance) {
        var account = walletService.createAccount("test-client", currency, "primary-user",
                null, null, 0, false, 0).blockingGet();
        if (initialBalance > 0) {
            walletService.credit(account.getId(), "test-client", "seed-" + UUID.randomUUID(),
                    initialBalance, currency, null).blockingGet();
        }
        return account.getId();
    }

    protected UUID createTestAccountWithConstraints(String currency, long initialBalance,
                                                     Long maxBalance, long minBalance,
                                                     boolean allowOverdraft, long overdraftLimit) {
        var account = walletService.createAccount("test-client", currency, "primary-user",
                null, maxBalance, minBalance, allowOverdraft, overdraftLimit).blockingGet();
        if (initialBalance > 0) {
            walletService.credit(account.getId(), "test-client", "seed-" + UUID.randomUUID(),
                    initialBalance, currency, null).blockingGet();
        }
        return account.getId();
    }

    protected void assertBalanceInvariant(UUID accountId) {
        RowSet<Row> rows = pool.preparedQuery(
                "SELECT a.posted_balance, " +
                        "COALESCE(SUM(CASE WHEN t.type = 'CREDIT' AND t.status = 'COMMITTED' THEN t.amount ELSE 0 END), 0) - " +
                        "COALESCE(SUM(CASE WHEN t.type = 'DEBIT' AND t.status = 'COMMITTED' THEN t.amount ELSE 0 END), 0) AS computed_balance " +
                        "FROM accounts a " +
                        "LEFT JOIN transactions t ON t.account_id = a.id " +
                        "WHERE a.id = $1 " +
                        "GROUP BY a.posted_balance"
        ).rxExecute(Tuple.of(accountId)).blockingGet();

        var row = rows.iterator().next();
        long postedBalance = row.getDelegate().getLong("posted_balance");
        long computedBalance = row.getDelegate().getLong("computed_balance");
        assertEquals(postedBalance, computedBalance,
                "Balance invariant violated! posted_balance=" + postedBalance +
                        " but SUM(credits)-SUM(debits)=" + computedBalance);
    }
}
