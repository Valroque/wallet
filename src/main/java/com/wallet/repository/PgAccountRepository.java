package com.wallet.repository;

import com.wallet.model.Account;
import com.wallet.model.AccountOwner;
import com.wallet.model.AccountStatus;
import com.wallet.repository.port.AccountRepositoryPort;
import com.wallet.repository.port.ReadOnlyAccountRepositoryPort;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.vertx.rxjava3.sqlclient.SqlClient;
import io.vertx.rxjava3.sqlclient.Tuple;
import io.vertx.sqlclient.Row;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Postgres implementation of account data access. Executes all SQL for account CRUD,
 * balance mutations, status/constraint updates, and owner management using the
 * Vert.x reactive SQL client. Bound to either a pool (read-only) or a transactional
 * connection (writes via UnitOfWork).
 */
public class PgAccountRepository implements AccountRepositoryPort, ReadOnlyAccountRepositoryPort {

    private final SqlClient client;

    public PgAccountRepository(SqlClient client) {
        this.client = client;
    }

    @Override
    public Single<Account> create(String clientId, String currency, Long maxBalance, long minBalance,
                                   boolean allowOverdraft, long overdraftLimit) {
        return client.preparedQuery(
                "INSERT INTO accounts (client_id, currency, max_balance, min_balance, allow_overdraft, overdraft_limit) " +
                        "VALUES ($1, $2, $3, $4, $5, $6) RETURNING *"
        )
                .rxExecute(Tuple.of(clientId, currency, maxBalance, minBalance, allowOverdraft, overdraftLimit))
                .map(rows -> mapAccount(rows.iterator().next().getDelegate()));
    }

    @Override
    public Maybe<Account> findById(UUID id) {
        return client.preparedQuery("SELECT * FROM accounts WHERE id = $1")
                .rxExecute(Tuple.of(id))
                .flatMapMaybe(rows -> {
                    var it = rows.iterator();
                    return it.hasNext() ? Maybe.just(mapAccount(it.next().getDelegate())) : Maybe.empty();
                });
    }

    @Override
    public Maybe<Account> creditBalance(UUID id, long amount, String currency) {
        return client.preparedQuery(
                "UPDATE accounts SET posted_balance = posted_balance + $1, version = version + 1, updated_at = now() " +
                        "WHERE id = $2 AND currency = $3 " +
                        "AND status IN ('ACTIVE', 'DEBIT_BLOCKED') " +
                        "AND (max_balance IS NULL OR posted_balance + $1 <= max_balance) " +
                        "RETURNING *"
        )
                .rxExecute(Tuple.of(amount, id, currency))
                .flatMapMaybe(rows -> {
                    var it = rows.iterator();
                    return it.hasNext() ? Maybe.just(mapAccount(it.next().getDelegate())) : Maybe.empty();
                });
    }

    @Override
    public Maybe<Account> debitBalance(UUID id, long amount, String currency) {
        return client.preparedQuery(
                "UPDATE accounts SET posted_balance = posted_balance - $1, version = version + 1, updated_at = now() " +
                        "WHERE id = $2 AND currency = $3 " +
                        "AND status IN ('ACTIVE', 'CREDIT_BLOCKED') " +
                        "AND CASE " +
                        "  WHEN allow_overdraft THEN (posted_balance - pending_debit - $1) >= -overdraft_limit " +
                        "  ELSE (posted_balance - pending_debit - $1) >= min_balance " +
                        "END " +
                        "RETURNING *"
        )
                .rxExecute(Tuple.of(amount, id, currency))
                .flatMapMaybe(rows -> {
                    var it = rows.iterator();
                    return it.hasNext() ? Maybe.just(mapAccount(it.next().getDelegate())) : Maybe.empty();
                });
    }

    @Override
    public Maybe<Account> holdDebit(UUID id, long amount, String currency) {
        return client.preparedQuery(
                "UPDATE accounts SET pending_debit = pending_debit + $1, version = version + 1, updated_at = now() " +
                        "WHERE id = $2 AND currency = $3 " +
                        "AND status IN ('ACTIVE', 'CREDIT_BLOCKED') " +
                        "AND CASE " +
                        "  WHEN allow_overdraft THEN (posted_balance - pending_debit - $1) >= -overdraft_limit " +
                        "  ELSE (posted_balance - pending_debit - $1) >= min_balance " +
                        "END " +
                        "RETURNING *"
        )
                .rxExecute(Tuple.of(amount, id, currency))
                .flatMapMaybe(rows -> {
                    var it = rows.iterator();
                    return it.hasNext() ? Maybe.just(mapAccount(it.next().getDelegate())) : Maybe.empty();
                });
    }

    @Override
    public Maybe<Account> holdCredit(UUID id, long amount, String currency) {
        return client.preparedQuery(
                "UPDATE accounts SET pending_credit = pending_credit + $1, version = version + 1, updated_at = now() " +
                        "WHERE id = $2 AND currency = $3 " +
                        "AND status IN ('ACTIVE', 'DEBIT_BLOCKED') " +
                        "RETURNING *"
        )
                .rxExecute(Tuple.of(amount, id, currency))
                .flatMapMaybe(rows -> {
                    var it = rows.iterator();
                    return it.hasNext() ? Maybe.just(mapAccount(it.next().getDelegate())) : Maybe.empty();
                });
    }

    @Override
    public Maybe<Account> commitDebitHold(UUID id, long commitAmount, long holdAmount) {
        return client.preparedQuery(
                "UPDATE accounts SET " +
                        "posted_balance = posted_balance - $1, " +
                        "pending_debit = pending_debit - $2, " +
                        "version = version + 1, updated_at = now() " +
                        "WHERE id = $3 AND status IN ('ACTIVE', 'CREDIT_BLOCKED') RETURNING *"
        )
                .rxExecute(Tuple.of(commitAmount, holdAmount, id))
                .flatMapMaybe(rows -> {
                    var it = rows.iterator();
                    return it.hasNext() ? Maybe.just(mapAccount(it.next().getDelegate())) : Maybe.empty();
                });
    }

    @Override
    public Maybe<Account> commitCreditHold(UUID id, long commitAmount, long holdAmount) {
        return client.preparedQuery(
                "UPDATE accounts SET " +
                        "posted_balance = posted_balance + $1, " +
                        "pending_credit = pending_credit - $2, " +
                        "version = version + 1, updated_at = now() " +
                        "WHERE id = $3 AND status IN ('ACTIVE', 'DEBIT_BLOCKED') " +
                        "AND (max_balance IS NULL OR posted_balance + $1 <= max_balance) " +
                        "RETURNING *"
        )
                .rxExecute(Tuple.of(commitAmount, holdAmount, id))
                .flatMapMaybe(rows -> {
                    var it = rows.iterator();
                    return it.hasNext() ? Maybe.just(mapAccount(it.next().getDelegate())) : Maybe.empty();
                });
    }

    @Override
    public Maybe<Account> voidDebitHold(UUID id, long holdAmount) {
        return client.preparedQuery(
                "UPDATE accounts SET pending_debit = pending_debit - $1, " +
                        "version = version + 1, updated_at = now() " +
                        "WHERE id = $2 RETURNING *"
        )
                .rxExecute(Tuple.of(holdAmount, id))
                .flatMapMaybe(rows -> {
                    var it = rows.iterator();
                    return it.hasNext() ? Maybe.just(mapAccount(it.next().getDelegate())) : Maybe.empty();
                });
    }

    @Override
    public Maybe<Account> voidCreditHold(UUID id, long holdAmount) {
        return client.preparedQuery(
                "UPDATE accounts SET pending_credit = pending_credit - $1, " +
                        "version = version + 1, updated_at = now() " +
                        "WHERE id = $2 RETURNING *"
        )
                .rxExecute(Tuple.of(holdAmount, id))
                .flatMapMaybe(rows -> {
                    var it = rows.iterator();
                    return it.hasNext() ? Maybe.just(mapAccount(it.next().getDelegate())) : Maybe.empty();
                });
    }

    @Override
    public Maybe<Account> updateStatus(UUID id, String newStatus) {
        return client.preparedQuery(
                "UPDATE accounts SET status = $1, version = version + 1, updated_at = now() " +
                        "WHERE id = $2 RETURNING *"
        )
                .rxExecute(Tuple.of(newStatus, id))
                .flatMapMaybe(rows -> {
                    var it = rows.iterator();
                    return it.hasNext() ? Maybe.just(mapAccount(it.next().getDelegate())) : Maybe.empty();
                });
    }

    @Override
    public Maybe<Account> updateConstraints(UUID id, Long maxBalance, long minBalance,
                                             boolean allowOverdraft, long overdraftLimit) {
        return client.preparedQuery(
                "UPDATE accounts SET max_balance = $1, min_balance = $2, allow_overdraft = $3, " +
                        "overdraft_limit = $4, version = version + 1, updated_at = now() " +
                        "WHERE id = $5 RETURNING *"
        )
                .rxExecute(Tuple.of(maxBalance, minBalance, allowOverdraft, overdraftLimit, id))
                .flatMapMaybe(rows -> {
                    var it = rows.iterator();
                    return it.hasNext() ? Maybe.just(mapAccount(it.next().getDelegate())) : Maybe.empty();
                });
    }

    @Override
    public Single<AccountOwner> addOwner(UUID accountId, String userId, String role) {
        return client.preparedQuery(
                "INSERT INTO account_owners (account_id, user_id, role) VALUES ($1, $2, $3) RETURNING *"
        )
                .rxExecute(Tuple.of(accountId, userId, role))
                .map(rows -> mapOwner(rows.iterator().next().getDelegate()));
    }

    @Override
    public Single<List<AccountOwner>> findOwners(UUID accountId) {
        return client.preparedQuery(
                "SELECT * FROM account_owners WHERE account_id = $1 ORDER BY role, created_at"
        )
                .rxExecute(Tuple.of(accountId))
                .map(rows -> {
                    List<AccountOwner> list = new ArrayList<>();
                    for (var row : rows) list.add(mapOwner(row.getDelegate()));
                    return list;
                });
    }

    @Override
    public Single<Integer> countSecondaryOwners(UUID accountId) {
        return client.preparedQuery(
                "SELECT COUNT(*) as cnt FROM account_owners WHERE account_id = $1 AND role = 'SECONDARY'"
        )
                .rxExecute(Tuple.of(accountId))
                .map(rows -> rows.iterator().next().getDelegate().getInteger("cnt"));
    }

    @Override
    public Completable removeOwner(UUID accountId, String userId) {
        return client.preparedQuery(
                "DELETE FROM account_owners WHERE account_id = $1 AND user_id = $2"
        )
                .rxExecute(Tuple.of(accountId, userId))
                .ignoreElement();
    }

    @Override
    public Maybe<AccountOwner> findOwner(UUID accountId, String userId) {
        return client.preparedQuery(
                "SELECT * FROM account_owners WHERE account_id = $1 AND user_id = $2"
        )
                .rxExecute(Tuple.of(accountId, userId))
                .flatMapMaybe(rows -> {
                    var it = rows.iterator();
                    return it.hasNext() ? Maybe.just(mapOwner(it.next().getDelegate())) : Maybe.empty();
                });
    }

    @Override
    public Maybe<Account> findByIdForUpdate(UUID id) {
        return client.preparedQuery("SELECT * FROM accounts WHERE id = $1 FOR UPDATE")
                .rxExecute(Tuple.of(id))
                .flatMapMaybe(rows -> {
                    var it = rows.iterator();
                    return it.hasNext() ? Maybe.just(mapAccount(it.next().getDelegate())) : Maybe.empty();
                });
    }

    // ==================== Row Mappers ====================

    private static Account mapAccount(Row row) {
        Long maxBalance = row.getValue("max_balance") != null
                ? ((Number) row.getValue("max_balance")).longValue() : null;
        return new Account(
                row.getUUID("id"),
                row.getString("client_id"),
                row.getString("currency"),
                row.getLong("posted_balance"),
                row.getLong("pending_debit"),
                row.getLong("pending_credit"),
                AccountStatus.valueOf(row.getString("status")),
                maxBalance,
                row.getLong("min_balance"),
                row.getBoolean("allow_overdraft"),
                row.getLong("overdraft_limit"),
                row.getLong("version"),
                row.getOffsetDateTime("created_at"),
                row.getOffsetDateTime("updated_at")
        );
    }

    private static AccountOwner mapOwner(Row row) {
        return new AccountOwner(
                row.getUUID("account_id"),
                row.getString("user_id"),
                AccountOwner.Role.valueOf(row.getString("role")),
                row.getOffsetDateTime("created_at")
        );
    }
}
