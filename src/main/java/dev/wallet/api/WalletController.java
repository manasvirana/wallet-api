package dev.wallet.api;

import java.net.URI;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import tools.jackson.databind.JsonNode;

import static dev.wallet.api.WalletException.Code.INVALID_REQUEST;

@RestController
public class WalletController {

    private final WalletService wallet;

    public WalletController(WalletService wallet) {
        this.wallet = wallet;
    }

    @PostMapping("/accounts")
    public ResponseEntity<AccountBalance> createAccount() {
        AccountBalance account = wallet.createAccount();
        URI location = URI.create("/accounts/" + account.accountId() + "/balance");
        return ResponseEntity.created(location).body(account);
    }

    @GetMapping("/accounts/{accountId}/balance")
    public AccountBalance getBalance(@PathVariable String accountId) {
        return wallet.getBalance(accountId);
    }

    @PostMapping("/accounts/{accountId}/deposits")
    public AccountBalance deposit(@PathVariable String accountId, @RequestBody DepositRequest request) {
        return wallet.deposit(accountId, parseAmount(request.amountPaise()));
    }

    @PostMapping("/transfers")
    public ResponseEntity<Void> transfer(@RequestBody TransferRequest request) {
        wallet.transfer(
                parseAccountId(request.fromAccountId(), "fromAccountId"),
                parseAccountId(request.toAccountId(), "toAccountId"),
                parseAmount(request.amountPaise())
        );
        return ResponseEntity.noContent().build();
    }

    private static long parseAmount(JsonNode amount) {
        if (amount == null || !amount.isIntegralNumber() || !amount.canConvertToLong()) {
            throw WalletException.invalidAmount();
        }
        return amount.longValue();
    }

    private static String parseAccountId(JsonNode id, String field) {
        if (id == null || !id.isString() || id.stringValue().isBlank()) {
            throw new WalletException(INVALID_REQUEST, field + " must be a nonempty string.");
        }
        return id.stringValue();
    }

    @ExceptionHandler(WalletException.class)
    ResponseEntity<ApiError> walletError(WalletException error) {
        HttpStatus status = switch (error.code()) {
            case ACCOUNT_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case BALANCE_LIMIT_EXCEEDED, INSUFFICIENT_FUNDS -> HttpStatus.CONFLICT;
            case INVALID_AMOUNT, INVALID_REQUEST, SAME_ACCOUNT -> HttpStatus.BAD_REQUEST;
        };
        return ResponseEntity.status(status).body(new ApiError(error.code().name(), error.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiError> invalidRequest() {
        return ResponseEntity.badRequest().body(new ApiError(INVALID_REQUEST.name(), "Send a valid JSON object."));
    }

    record DepositRequest(JsonNode amountPaise) {
    }

    record TransferRequest(JsonNode fromAccountId, JsonNode toAccountId, JsonNode amountPaise) {
    }

    record ApiError(String code, String message) {
    }
}
