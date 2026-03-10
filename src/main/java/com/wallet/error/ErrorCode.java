package com.wallet.error;

/**
 * Enumeration of all domain error codes, each mapped to an HTTP status and a default
 * human-readable message. Used by {@link WalletException} to signal business-rule
 * violations and lookup failures across all layers.
 */
public enum ErrorCode {

    ACCOUNT_NOT_FOUND(404, "Account not found"),
    TRANSACTION_NOT_FOUND(404, "Transaction not found"),
    INSUFFICIENT_FUNDS(422, "Insufficient funds"),
    CURRENCY_MISMATCH(400, "Transaction currency does not match account currency"),
    INVALID_REQUEST(400, "Invalid request"),
    ACCOUNT_NOT_ACTIVE(422, "Account status does not allow this operation"),
    INVALID_STATUS_TRANSITION(422, "Invalid status transition"),
    ACCOUNT_BALANCE_NOT_ZERO(422, "Cannot close account with non-zero balance or active holds"),
    OWNER_LIMIT_EXCEEDED(422, "Account already has maximum number of secondary owners"),
    OWNER_NOT_FOUND(404, "Owner not found on this account"),
    CANNOT_REMOVE_PRIMARY_OWNER(422, "Cannot remove primary owner"),
    MAX_BALANCE_EXCEEDED(422, "Credit would exceed maximum balance"),
    MIN_BALANCE_VIOLATED(422, "Debit would bring balance below minimum"),
    OVERDRAFT_LIMIT_EXCEEDED(422, "Debit would exceed overdraft limit"),
    HOLD_NOT_PENDING(422, "Hold is not in PENDING status"),
    COMMIT_EXCEEDS_HOLD(422, "Commit amount exceeds original hold amount"),
    REVERSAL_EXCEEDS_ORIGINAL(422, "Reversal amount exceeds remaining reversible amount"),
    CANNOT_REVERSE_REVERSAL(422, "Cannot reverse a reversal transaction"),
    CANNOT_REVERSE_PENDING(422, "Cannot reverse a transaction that is not committed"),
    BATCH_TOO_LARGE(400, "Batch size exceeds maximum allowed"),
    BATCH_ENTRY_FAILED(422, "Batch failed due to an entry error"),
    HOLD_EXPIRED(422, "Hold has expired"),
    DUPLICATE_TRANSACTION(409, "Duplicate transaction"),
    IDEMPOTENCY_MISMATCH(422, "Request parameters differ from original request with same idempotency key"),
    AMOUNT_TOO_LARGE(400, "Amount exceeds maximum allowed value"),
    CONSTRAINT_CONFLICTS_WITH_BALANCE(422, "New constraint would be violated by current balance"),
    UNAUTHORIZED(401, "Invalid or missing API key");

    private final int httpStatus;
    private final String message;

    ErrorCode(int httpStatus, String message) {
        this.httpStatus = httpStatus;
        this.message = message;
    }

    public int getHttpStatus() { return httpStatus; }
    public String getMessage() { return message; }
}
