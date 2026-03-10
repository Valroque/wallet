package com.wallet.repository;

import com.wallet.error.ErrorCode;
import com.wallet.error.WalletException;
import com.wallet.model.Transaction;
import com.wallet.repository.port.ReadOnlyTransactionRepositoryPort;
import com.wallet.repository.port.TransactionRepositoryPort;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.vertx.core.json.JsonObject;
import io.vertx.pgclient.PgException;
import io.vertx.rxjava3.sqlclient.SqlClient;
import io.vertx.rxjava3.sqlclient.Tuple;
import io.vertx.sqlclient.Row;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static io.vertx.rxjava3.sqlclient.Tuple.tuple;

/**
 * Postgres implementation of transaction data access. Executes all SQL for inserting
 * ledger entries, updating statuses, computing reversal sums, listing transactions,
 * and marking expired holds using the Vert.x reactive SQL client.
 */
public class PgTransactionRepository implements TransactionRepositoryPort, ReadOnlyTransactionRepositoryPort {

    private final SqlClient client;

    private static final String UNIQUE_VIOLATION = "23505";

    public PgTransactionRepository(SqlClient client) {
        this.client = client;
    }

    @Override
    public Single<Transaction> insert(Transaction txn) {
        return client.preparedQuery(
                "INSERT INTO transactions (account_id, client_id, transaction_id, type, status, amount, " +
                        "currency, posted_balance_after, reversal_of, original_hold_amount, expires_at, metadata) " +
                        "VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12) RETURNING *"
        )
                .rxExecute(tuple()
                        .addUUID(txn.getAccountId())
                        .addString(txn.getClientId())
                        .addString(txn.getTransactionId())
                        .addString(txn.getType().name())
                        .addString(txn.getStatus().name())
                        .addLong(txn.getAmount())
                        .addString(txn.getCurrency())
                        .addValue(txn.getPostedBalanceAfter())
                        .addValue(txn.getReversalOf())
                        .addValue(txn.getOriginalHoldAmount())
                        .addValue(txn.getExpiresAt())
                        .addValue(txn.getMetadata())
                )
                .map(rows -> mapTransaction(rows.iterator().next().getDelegate()))
                .onErrorResumeNext(err -> {
                    Throwable cause = err;
                    while (cause != null) {
                        if (cause instanceof PgException pgEx && UNIQUE_VIOLATION.equals(pgEx.getCode())) {
                            return Single.error(new WalletException(ErrorCode.DUPLICATE_TRANSACTION));
                        }
                        cause = cause.getCause();
                    }
                    return Single.error(err);
                });
    }

    @Override
    public Maybe<Transaction> findById(UUID id) {
        return client.preparedQuery("SELECT * FROM transactions WHERE id = $1")
                .rxExecute(Tuple.of(id))
                .flatMapMaybe(rows -> {
                    var it = rows.iterator();
                    return it.hasNext() ? Maybe.just(mapTransaction(it.next().getDelegate())) : Maybe.empty();
                });
    }

    @Override
    public Maybe<Transaction> findByClientAndTxnId(String clientId, String transactionId) {
        return client.preparedQuery(
                "SELECT * FROM transactions WHERE client_id = $1 AND transaction_id = $2"
        )
                .rxExecute(Tuple.of(clientId, transactionId))
                .flatMapMaybe(rows -> {
                    var it = rows.iterator();
                    return it.hasNext() ? Maybe.just(mapTransaction(it.next().getDelegate())) : Maybe.empty();
                });
    }

    @Override
    public Single<List<Transaction>> listByAccountId(UUID accountId, int limit, int offset) {
        return client.preparedQuery(
                "SELECT * FROM transactions WHERE account_id = $1 ORDER BY created_at DESC LIMIT $2 OFFSET $3"
        )
                .rxExecute(Tuple.of(accountId, limit, offset))
                .map(rows -> {
                    List<Transaction> list = new ArrayList<>();
                    for (var row : rows) list.add(mapTransaction(row.getDelegate()));
                    return list;
                });
    }

    @Override
    public Maybe<Transaction> updateStatus(UUID id, Transaction.Status newStatus,
                                            long commitAmount, Long postedBalanceAfter) {
        return client.preparedQuery(
                "UPDATE transactions SET status = $1, amount = $2, posted_balance_after = $3, " +
                        "updated_at = now() " +
                        "WHERE id = $4 AND status = 'PENDING' RETURNING *"
        )
                .rxExecute(Tuple.of(newStatus.name(), commitAmount, postedBalanceAfter, id))
                .flatMapMaybe(rows -> {
                    var it = rows.iterator();
                    return it.hasNext() ? Maybe.just(mapTransaction(it.next().getDelegate())) : Maybe.empty();
                });
    }

    @Override
    public Single<Long> sumReversalAmounts(UUID originalTxnId) {
        return client.preparedQuery(
                "SELECT COALESCE(SUM(amount), 0) as total FROM transactions " +
                        "WHERE reversal_of = $1 AND status = 'COMMITTED'"
        )
                .rxExecute(Tuple.of(originalTxnId))
                .map(rows -> rows.iterator().next().getDelegate().getLong("total"));
    }

    @Override
    public Single<List<Transaction>> findExpiredHolds(int batchSize) {
        return client.preparedQuery(
                "SELECT * FROM transactions WHERE status = 'PENDING' AND expires_at IS NOT NULL " +
                        "AND expires_at <= now() LIMIT $1"
        )
                .rxExecute(Tuple.of(batchSize))
                .map(rows -> {
                    List<Transaction> list = new ArrayList<>();
                    for (var row : rows) list.add(mapTransaction(row.getDelegate()));
                    return list;
                });
    }

    @Override
    public Maybe<Transaction> markExpired(UUID id) {
        return client.preparedQuery(
                "UPDATE transactions SET status = 'EXPIRED', updated_at = now() " +
                        "WHERE id = $1 AND status = 'PENDING' RETURNING *"
        )
                .rxExecute(Tuple.of(id))
                .flatMapMaybe(rows -> {
                    var it = rows.iterator();
                    return it.hasNext() ? Maybe.just(mapTransaction(it.next().getDelegate())) : Maybe.empty();
                });
    }

    @Override
    public Maybe<Transaction> findByIdForUpdate(UUID id) {
        return client.preparedQuery("SELECT * FROM transactions WHERE id = $1 FOR UPDATE")
                .rxExecute(Tuple.of(id))
                .flatMapMaybe(rows -> {
                    var it = rows.iterator();
                    return it.hasNext() ? Maybe.just(mapTransaction(it.next().getDelegate())) : Maybe.empty();
                });
    }

    // ==================== Row Mapper ====================

    private static Transaction mapTransaction(Row row) {
        Long postedBalanceAfter = row.getValue("posted_balance_after") != null
                ? ((Number) row.getValue("posted_balance_after")).longValue() : null;
        Long originalHoldAmount = row.getValue("original_hold_amount") != null
                ? ((Number) row.getValue("original_hold_amount")).longValue() : null;
        return new Transaction(
                row.getUUID("id"),
                row.getUUID("account_id"),
                row.getString("client_id"),
                row.getString("transaction_id"),
                Transaction.Type.valueOf(row.getString("type")),
                Transaction.Status.valueOf(row.getString("status")),
                row.getLong("amount"),
                row.getString("currency"),
                postedBalanceAfter,
                row.getUUID("reversal_of"),
                originalHoldAmount,
                row.getOffsetDateTime("expires_at"),
                row.getValue("metadata") != null ? (JsonObject) row.getValue("metadata") : null,
                row.getOffsetDateTime("created_at"),
                row.getOffsetDateTime("updated_at")
        );
    }
}
