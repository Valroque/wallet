package com.wallet.repository;

import com.wallet.error.ErrorCode;
import com.wallet.error.WalletException;
import com.wallet.repository.port.IdempotencyPort;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.vertx.rxjava3.sqlclient.SqlClient;
import io.vertx.rxjava3.sqlclient.Tuple;

import java.util.UUID;

/**
 * Postgres implementation of idempotency key storage. Checks, records, and reaps
 * idempotency keys with TTL and request hash mismatch detection.
 */
public class PgIdempotencyRepository implements IdempotencyPort {

    private final SqlClient client;

    public PgIdempotencyRepository(SqlClient client) {
        this.client = client;
    }

    @Override
    public Maybe<UUID> check(String clientId, String transactionId, String requestHash) {
        return client.preparedQuery(
                "SELECT request_hash, response_id FROM idempotency_keys " +
                "WHERE client_id = $1 AND transaction_id = $2 AND expires_at > now()"
        )
                .rxExecute(Tuple.of(clientId, transactionId))
                .flatMapMaybe(rows -> {
                    var it = rows.iterator();
                    if (!it.hasNext()) {
                        return Maybe.empty();
                    }
                    var row = it.next();
                    String storedHash = row.getDelegate().getString("request_hash");
                    if (!storedHash.equals(requestHash)) {
                        return Maybe.error(new WalletException(ErrorCode.IDEMPOTENCY_MISMATCH,
                                "Request parameters differ from original request with same idempotency key"));
                    }
                    Object responseId = row.getDelegate().getValue("response_id");
                    if (responseId != null) {
                        return Maybe.just((UUID) responseId);
                    }
                    return Maybe.empty();
                });
    }

    @Override
    public Single<Boolean> record(String clientId, String transactionId, String requestHash) {
        return client.preparedQuery(
                "INSERT INTO idempotency_keys (client_id, transaction_id, request_hash) " +
                "VALUES ($1, $2, $3) " +
                "ON CONFLICT (client_id, transaction_id) DO NOTHING"
        )
                .rxExecute(Tuple.of(clientId, transactionId, requestHash))
                .map(rows -> rows.rowCount() > 0);
    }

    @Override
    public Completable setResponseId(String clientId, String transactionId, UUID responseId) {
        return client.preparedQuery(
                "UPDATE idempotency_keys SET response_id = $1 " +
                "WHERE client_id = $2 AND transaction_id = $3"
        )
                .rxExecute(Tuple.of(responseId, clientId, transactionId))
                .ignoreElement();
    }

    @Override
    public Single<Integer> reapExpired(int batchSize) {
        return client.preparedQuery(
                "DELETE FROM idempotency_keys WHERE ctid IN (SELECT ctid FROM idempotency_keys WHERE expires_at <= now() LIMIT $1)"
        )
                .rxExecute(Tuple.of(batchSize))
                .map(rows -> rows.rowCount());
    }
}
