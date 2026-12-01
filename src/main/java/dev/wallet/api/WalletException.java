package dev.wallet.api;

final class WalletException extends RuntimeException {

    enum Code {
        ACCOUNT_NOT_FOUND,
        BALANCE_LIMIT_EXCEEDED,
        INSUFFICIENT_FUNDS,
        INVALID_AMOUNT,
        INVALID_REQUEST,
        SAME_ACCOUNT
    }

    private final Code code;

    WalletException(Code code, String message) {
        super(message);
        this.code = code;
    }

    Code code() {
        return code;
    }

    static WalletException invalidAmount() {
        return new WalletException(Code.INVALID_AMOUNT, "amountPaise must be a positive 64-bit integer.");
    }
}
