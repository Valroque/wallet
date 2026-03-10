package com.wallet.handler;

import com.wallet.error.ErrorCode;
import com.wallet.error.WalletException;
import com.wallet.model.AccountStatus;
import com.wallet.service.WalletService;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import io.vertx.rxjava3.ext.web.RoutingContext;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * HTTP request handler for account lifecycle endpoints: create account, get account,
 * update status, update constraints, and manage owners. Validates input shape and
 * delegates all business logic to {@link WalletService}.
 */
public class AccountHandler {

    private static final int MAX_CLIENT_ID_LENGTH = 128;
    private static final int MAX_USER_ID_LENGTH = 128;

    private final WalletService walletService;

    public AccountHandler(WalletService walletService) {
        this.walletService = walletService;
    }

    public void create(RoutingContext ctx) {
        JsonObject body = requireBody(ctx);
        if (body == null) return;

        String clientId = body.getString("client_id");
        String currency = body.getString("currency");
        String primaryUserId = body.getString("primary_owner");

        if (isBlank(clientId) || isBlank(currency) || currency.length() != 3 || isBlank(primaryUserId)) {
            ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST,
                    "client_id, currency (3-letter ISO code), and primary_owner are required"));
            return;
        }
        if (clientId.length() > MAX_CLIENT_ID_LENGTH) {
            ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST,
                    "client_id exceeds maximum length of " + MAX_CLIENT_ID_LENGTH));
            return;
        }
        if (primaryUserId.length() > MAX_USER_ID_LENGTH) {
            ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST,
                    "primary_owner exceeds maximum length of " + MAX_USER_ID_LENGTH));
            return;
        }

        List<String> secondaryOwners = new ArrayList<>();
        JsonArray secondaryArr = body.getJsonArray("secondary_owners");
        if (secondaryArr != null) {
            for (int i = 0; i < secondaryArr.size(); i++) {
                String secId = secondaryArr.getString(i);
                if (isBlank(secId) || secId.length() > MAX_USER_ID_LENGTH) {
                    ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST,
                            "secondary_owners[" + i + "] is blank or exceeds max length of " + MAX_USER_ID_LENGTH));
                    return;
                }
                secondaryOwners.add(secId);
            }
        }

        // Parse constraints
        Long maxBalance = body.getLong("max_balance");
        long minBalance = body.getLong("min_balance", 0L);
        boolean allowOverdraft = body.getBoolean("allow_overdraft", false);
        long overdraftLimit = body.getLong("overdraft_limit", 0L);

        walletService.createAccount(clientId, currency.toUpperCase(), primaryUserId, secondaryOwners,
                        maxBalance, minBalance, allowOverdraft, overdraftLimit)
                .subscribe(
                        account -> respond(ctx, 201, account.toJson()),
                        ctx::fail
                );
    }

    public void get(RoutingContext ctx) {
        UUID id = parseId(ctx);
        if (id == null) return;

        walletService.getAccount(id)
                .subscribe(
                        account -> respond(ctx, 200, account.toJson()),
                        ctx::fail
                );
    }

    public void updateStatus(RoutingContext ctx) {
        UUID id = parseId(ctx);
        if (id == null) return;

        JsonObject body = requireBody(ctx);
        if (body == null) return;

        if (isBlank(body.getString("status"))) {
            ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST, "status is required"));
            return;
        }

        AccountStatus newStatus;
        try {
            newStatus = AccountStatus.valueOf(body.getString("status").toUpperCase());
        } catch (IllegalArgumentException e) {
            ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST,
                    "Invalid status. Valid: ACTIVE, CREDIT_BLOCKED, DEBIT_BLOCKED, FROZEN, CLOSED"));
            return;
        }

        walletService.updateStatus(id, newStatus)
                .subscribe(account -> respond(ctx, 200, account.toJson()), ctx::fail);
    }

    public void updateConstraints(RoutingContext ctx) {
        UUID id = parseId(ctx);
        if (id == null) return;

        JsonObject body = requireBody(ctx);
        if (body == null) return;

        Long maxBalance = body.getLong("max_balance");
        long minBalance = body.getLong("min_balance", 0L);
        boolean allowOverdraft = body.getBoolean("allow_overdraft", false);
        long overdraftLimit = body.getLong("overdraft_limit", 0L);

        walletService.updateConstraints(id, maxBalance, minBalance, allowOverdraft, overdraftLimit)
                .subscribe(account -> respond(ctx, 200, account.toJson()), ctx::fail);
    }

    public void addOwner(RoutingContext ctx) {
        UUID id = parseId(ctx);
        if (id == null) return;

        JsonObject body = requireBody(ctx);
        if (body == null) return;

        String userId = body.getString("user_id");
        if (isBlank(userId)) {
            ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST, "user_id is required"));
            return;
        }
        if (userId.length() > MAX_USER_ID_LENGTH) {
            ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST,
                    "user_id exceeds maximum length of " + MAX_USER_ID_LENGTH));
            return;
        }

        walletService.addSecondaryOwner(id, userId)
                .subscribe(owner -> respond(ctx, 201, owner.toJson()), ctx::fail);
    }

    public void removeOwner(RoutingContext ctx) {
        UUID id = parseId(ctx);
        if (id == null) return;

        String userId = ctx.pathParam("userId");
        if (isBlank(userId)) {
            ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST, "userId path param is required"));
            return;
        }

        walletService.removeSecondaryOwner(id, userId)
                .subscribe(() -> ctx.response().setStatusCode(204).end(), err -> ctx.fail(err));
    }

    // --- Helpers ---

    private UUID parseId(RoutingContext ctx) {
        try {
            return UUID.fromString(ctx.pathParam("id"));
        } catch (IllegalArgumentException e) {
            ctx.fail(new WalletException(ErrorCode.INVALID_REQUEST, "Invalid account ID format"));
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

    private void respond(RoutingContext ctx, int status, JsonObject body) {
        ctx.response().setStatusCode(status)
                .putHeader("content-type", "application/json")
                .end(body.encode());
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
