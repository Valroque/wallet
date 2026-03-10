package com.wallet.handler;

import com.wallet.error.ErrorCode;
import com.wallet.error.WalletException;
import com.wallet.model.Transaction;
import com.wallet.service.WalletService;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.rxjava3.ext.web.RoutingContext;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * HTTP request handler for transaction endpoints: credit, debit, hold, commit hold,
 * void hold, reverse, bulk transact, and list transactions. Validates input shape
 * and delegates all business logic to {@link WalletService}.
 */
public class TransactionHandler {

    private static final int MAX_CLIENT_ID_LENGTH = 128;
    private static final int MAX_TRANSACTION_ID_LENGTH = 256;

    private final WalletService walletService;
    private final int maxBatchSize;

    public TransactionHandler(WalletService walletService, int maxBatchSize) {
        this.walletService = walletService;
        this.maxBatchSize = maxBatchSize;
    }

    // ==================== Direct Credit/Debit ====================

    public void credit(RoutingContext ctx) {
        UUID accountId = parseAccountId(ctx);
        if (accountId == null) return;

        JsonObject body = requireBody(ctx);
        if (body == null) return;

        String error = validateTxnRequest(body);
        if (error != null) {
            ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST, error));
            return;
        }

        walletService.credit(accountId,
                        body.getString("client_id"), body.getString("transaction_id"),
                        body.getLong("amount"), body.getString("currency").toUpperCase(),
                        body.getJsonObject("metadata"))
                .subscribe(txn -> respond(ctx, 201, txn.toJson()), ctx::fail);
    }

    public void debit(RoutingContext ctx) {
        UUID accountId = parseAccountId(ctx);
        if (accountId == null) return;

        JsonObject body = requireBody(ctx);
        if (body == null) return;

        String error = validateTxnRequest(body);
        if (error != null) {
            ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST, error));
            return;
        }

        walletService.debit(accountId,
                        body.getString("client_id"), body.getString("transaction_id"),
                        body.getLong("amount"), body.getString("currency").toUpperCase(),
                        body.getJsonObject("metadata"))
                .subscribe(txn -> respond(ctx, 201, txn.toJson()), ctx::fail);
    }

    // ==================== Holds ====================

    public void hold(RoutingContext ctx) {
        UUID accountId = parseAccountId(ctx);
        if (accountId == null) return;

        JsonObject body = requireBody(ctx);
        if (body == null) return;

        String error = validateTxnRequest(body);
        if (error != null) {
            ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST, error));
            return;
        }

        String typeStr = body.getString("type");
        if (isBlank(typeStr) || (!typeStr.equalsIgnoreCase("CREDIT") && !typeStr.equalsIgnoreCase("DEBIT"))) {
            ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST, "type must be CREDIT or DEBIT"));
            return;
        }
        Transaction.Type type = Transaction.Type.valueOf(typeStr.toUpperCase());

        OffsetDateTime expiresAt = null;
        String expiresAtStr = body.getString("expires_at");
        if (expiresAtStr != null) {
            try {
                expiresAt = OffsetDateTime.parse(expiresAtStr);
            } catch (DateTimeParseException e) {
                ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST, "expires_at must be ISO 8601 format"));
                return;
            }
        }

        walletService.createHold(accountId,
                        body.getString("client_id"), body.getString("transaction_id"),
                        type, body.getLong("amount"), body.getString("currency").toUpperCase(),
                        expiresAt, body.getJsonObject("metadata"))
                .subscribe(txn -> respond(ctx, 201, txn.toJson()), ctx::fail);
    }

    public void commit(RoutingContext ctx) {
        UUID txnId = parseTxnId(ctx);
        if (txnId == null) return;

        JsonObject body = ctx.body().asJsonObject();
        Long amount = body != null ? body.getLong("amount") : null;
        if (amount != null && amount <= 0) {
            ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST, "commit amount must be positive"));
            return;
        }

        walletService.commitHold(txnId, amount)
                .subscribe(txn -> respond(ctx, 200, txn.toJson()), ctx::fail);
    }

    public void voidHold(RoutingContext ctx) {
        UUID txnId = parseTxnId(ctx);
        if (txnId == null) return;

        walletService.voidHold(txnId)
                .subscribe(txn -> respond(ctx, 200, txn.toJson()), ctx::fail);
    }

    // ==================== Reversals ====================

    public void reverse(RoutingContext ctx) {
        UUID txnId = parseTxnId(ctx);
        if (txnId == null) return;

        JsonObject body = requireBody(ctx);
        if (body == null) return;

        String clientId = body.getString("client_id");
        String transactionId = body.getString("transaction_id");
        if (isBlank(clientId) || isBlank(transactionId)) {
            ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST,
                    "client_id and transaction_id are required for reversal idempotency"));
            return;
        }
        if (clientId.length() > MAX_CLIENT_ID_LENGTH) {
            ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST,
                    "client_id exceeds maximum length of " + MAX_CLIENT_ID_LENGTH));
            return;
        }
        if (transactionId.length() > MAX_TRANSACTION_ID_LENGTH) {
            ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST,
                    "transaction_id exceeds maximum length of " + MAX_TRANSACTION_ID_LENGTH));
            return;
        }

        Long amount = body.getLong("amount");
        walletService.reverse(txnId, clientId, transactionId, amount, body.getJsonObject("metadata"))
                .subscribe(txn -> respond(ctx, 201, txn.toJson()), ctx::fail);
    }

    // ==================== Bulk ====================

    public void bulk(RoutingContext ctx) {
        JsonObject body = requireBody(ctx);
        if (body == null) return;

        JsonArray entries = body.getJsonArray("entries");
        if (entries == null || entries.isEmpty()) {
            ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST, "entries array is required and must not be empty"));
            return;
        }
        if (entries.size() > maxBatchSize) {
            ctx.fail(new WalletException(ErrorCode.BATCH_TOO_LARGE,
                    "Batch size " + entries.size() + " exceeds maximum " + maxBatchSize));
            return;
        }

        List<WalletService.BulkEntry> bulkEntries = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            JsonObject entry = entries.getJsonObject(i);
            String error = validateBulkEntry(entry, i);
            if (error != null) {
                ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST, error));
                return;
            }

            UUID accountId;
            try {
                accountId = UUID.fromString(entry.getString("account_id"));
            } catch (IllegalArgumentException e) {
                ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST,
                        "Invalid account_id format at entry index " + i));
                return;
            }

            bulkEntries.add(new WalletService.BulkEntry(
                    accountId,
                    entry.getString("client_id"),
                    entry.getString("transaction_id"),
                    Transaction.Type.valueOf(entry.getString("type").toUpperCase()),
                    entry.getLong("amount"),
                    entry.getString("currency").toUpperCase(),
                    entry.getJsonObject("metadata")
            ));
        }

        walletService.bulkTransact(bulkEntries)
                .subscribe(
                        txns -> {
                            JsonArray results = new JsonArray();
                            txns.forEach(t -> results.add(t.toJson()));
                            respond(ctx, 201, new JsonObject()
                                    .put("transactions", results)
                                    .put("count", txns.size()));
                        },
                        ctx::fail
                );
    }

    // ==================== Transaction Listing ====================

    public void list(RoutingContext ctx) {
        UUID accountId = parseAccountId(ctx);
        if (accountId == null) return;

        int limit = Math.min(Math.max(getQueryInt(ctx, "limit", 50), 1), 200);
        int offset = Math.max(getQueryInt(ctx, "offset", 0), 0);

        walletService.listTransactions(accountId, limit, offset)
                .subscribe(
                        txns -> {
                            JsonArray arr = new JsonArray();
                            txns.forEach(t -> arr.add(t.toJson()));
                            respond(ctx, 200, new JsonObject()
                                    .put("transactions", arr)
                                    .put("limit", limit)
                                    .put("offset", offset));
                        },
                        ctx::fail
                );
    }

    // ==================== Helpers ====================

    private UUID parseAccountId(RoutingContext ctx) {
        try {
            return UUID.fromString(ctx.pathParam("id"));
        } catch (IllegalArgumentException e) {
            ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST, "Invalid account ID format"));
            return null;
        }
    }

    private UUID parseTxnId(RoutingContext ctx) {
        try {
            return UUID.fromString(ctx.pathParam("txnId"));
        } catch (IllegalArgumentException e) {
            ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST, "Invalid transaction ID format"));
            return null;
        }
    }

    private JsonObject requireBody(RoutingContext ctx) {
        JsonObject body = ctx.body().asJsonObject();
        if (body == null) {
            ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST, "Request body is required"));
            return null;
        }
        return body;
    }

    private String validateTxnRequest(JsonObject body) {
        String clientId = body.getString("client_id");
        if (isBlank(clientId)) return "client_id is required";
        if (clientId.length() > MAX_CLIENT_ID_LENGTH) return "client_id exceeds maximum length of " + MAX_CLIENT_ID_LENGTH;
        String txnId = body.getString("transaction_id");
        if (isBlank(txnId)) return "transaction_id is required";
        if (txnId.length() > MAX_TRANSACTION_ID_LENGTH) return "transaction_id exceeds maximum length of " + MAX_TRANSACTION_ID_LENGTH;
        Long amount = body.getLong("amount");
        if (amount == null || amount <= 0) return "amount must be a positive integer";
        String currency = body.getString("currency");
        if (isBlank(currency) || currency.length() != 3) return "currency must be a 3-letter ISO code";
        return null;
    }

    private String validateBulkEntry(JsonObject entry, int index) {
        if (isBlank(entry.getString("account_id"))) return "account_id is required at entry index " + index;
        String clientId = entry.getString("client_id");
        if (isBlank(clientId)) return "client_id is required at entry index " + index;
        if (clientId.length() > MAX_CLIENT_ID_LENGTH) return "client_id exceeds max length at entry index " + index;
        String txnId = entry.getString("transaction_id");
        if (isBlank(txnId)) return "transaction_id is required at entry index " + index;
        if (txnId.length() > MAX_TRANSACTION_ID_LENGTH) return "transaction_id exceeds max length at entry index " + index;
        String type = entry.getString("type");
        if (isBlank(type) || (!type.equalsIgnoreCase("CREDIT") && !type.equalsIgnoreCase("DEBIT")))
            return "type must be CREDIT or DEBIT at entry index " + index;
        Long amount = entry.getLong("amount");
        if (amount == null || amount <= 0) return "amount must be a positive integer at entry index " + index;
        String currency = entry.getString("currency");
        if (isBlank(currency) || currency.length() != 3) return "currency must be 3-letter ISO code at entry index " + index;
        return null;
    }

    private int getQueryInt(RoutingContext ctx, String name, int defaultValue) {
        String val = ctx.request().getParam(name);
        if (val == null) return defaultValue;
        try { return Integer.parseInt(val); }
        catch (NumberFormatException e) { return defaultValue; }
    }

    private void respond(RoutingContext ctx, int status, JsonObject body) {
        ctx.response().setStatusCode(status)
                .putHeader("content-type", "application/json")
                .end(body.encode());
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
