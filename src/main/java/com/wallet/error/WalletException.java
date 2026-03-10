package com.wallet.error;

/**
 * Application-level exception that wraps an {@link ErrorCode}. Propagated reactively
 * via {@code Single.error()} and translated to HTTP responses by the global failure handler.
 */
public class WalletException extends RuntimeException {

    private final ErrorCode code;

    public WalletException(ErrorCode code) {
        super(code.getMessage());
        this.code = code;
    }

    public WalletException(ErrorCode code, String detail) {
        super(detail);
        this.code = code;
    }

    public ErrorCode getCode() { return code; }
    public int getHttpStatus() { return code.getHttpStatus(); }
}
