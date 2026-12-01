package dev.wallet.api;

import java.math.BigInteger;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class TransferIntegrationTest {

    @TempDir
    static Path databaseDirectory;

    @DynamicPropertySource
    static void configureDatabase(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> "jdbc:sqlite:" + databaseDirectory.resolve("wallet.db"));
    }

    @LocalServerPort
    private int port;

    private RestClient http;

    @BeforeEach
    void connect() {
        SimpleClientHttpRequestFactory requests = new SimpleClientHttpRequestFactory();
        requests.setConnectTimeout(Duration.ofSeconds(5));
        requests.setReadTimeout(Duration.ofSeconds(10));
        http = RestClient.builder().baseUrl("http://localhost:" + port).requestFactory(requests).build();
    }

    @Test
    void newAccountsStartAtZeroAndDepositsPreserveExactPaise() {
        String account = createAccount();
        expectBalance(account, 0);

        assertEquals(new AccountBalance(account, 1), deposit(account, 1));
        // The resulting odd number cannot be represented exactly as a floating-point double.
        long largeDeposit = 9_007_199_254_740_992L;
        assertEquals(new AccountBalance(account, largeDeposit + 1), deposit(account, largeDeposit));
        expectBalance(account, largeDeposit + 1);
    }

    @Test
    void transfersEntireBalance() {
        String sender = createAccount();
        String recipient = createAccount();
        deposit(sender, 1_250);
        deposit(recipient, 250);

        ResponseEntity<String> response = transfer(sender, recipient, 1_250);
        assertEquals(HttpStatus.NO_CONTENT, response.getStatusCode());
        assertNull(response.getBody());

        expectBalance(sender, 0);
        expectBalance(recipient, 1_500);
    }

    @Test
    void refusesTransferThatWouldOverdrawAndPreservesBothBalances() {
        String sender = createAccount();
        String recipient = createAccount();
        deposit(sender, 500);
        deposit(recipient, 250);

        expectTransferError(sender, recipient, 501, HttpStatus.CONFLICT, "INSUFFICIENT_FUNDS");

        expectBalance(sender, 500);
        expectBalance(recipient, 250);
    }

    @Test
    void rejectsInvalidAmountsAndSameAccountTransfers() {
        String sender = createAccount();
        String recipient = createAccount();
        deposit(sender, 500);

        BigInteger outsideLongRange = BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE);
        for (Object amount : List.of(0, -1, 1.5, 1.0, "1", true, outsideLongRange)) {
            expectRequestError(() -> postDeposit(sender, Map.of("amountPaise", amount)),
                    HttpStatus.BAD_REQUEST, "INVALID_AMOUNT");
            expectTransferError(sender, recipient, amount, HttpStatus.BAD_REQUEST, "INVALID_AMOUNT");
            expectBalance(sender, 500);
            expectBalance(recipient, 0);
        }
        expectTransferError(sender, sender, 100, HttpStatus.BAD_REQUEST, "SAME_ACCOUNT");
        expectBalance(sender, 500);
    }

    @Test
    void rejectsMalformedBodiesAndMissingFields() {
        String sender = createAccount();
        String recipient = createAccount();
        deposit(sender, 500);

        for (String body : List.of("", "{", "[]", "null")) {
            expectRequestError(() -> postDeposit(sender, body), HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
            expectRequestError(() -> postTransfer(body), HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        }
        for (String body : List.of("{}", "{\"amountPaise\":null}")) {
            expectRequestError(() -> postDeposit(sender, body), HttpStatus.BAD_REQUEST, "INVALID_AMOUNT");
        }

        expectRequestError(() -> postTransfer(Map.of("fromAccountId", sender, "toAccountId", recipient)),
                HttpStatus.BAD_REQUEST, "INVALID_AMOUNT");
        for (Map<String, ?> body : List.<Map<String, ?>>of(
                Map.of("toAccountId", recipient, "amountPaise", 100),
                Map.of("fromAccountId", sender, "amountPaise", 100),
                Map.of("fromAccountId", "  ", "toAccountId", recipient, "amountPaise", 100),
                Map.of("fromAccountId", sender, "toAccountId", 42, "amountPaise", 100))) {
            expectRequestError(() -> postTransfer(body), HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        }

        expectBalance(sender, 500);
        expectBalance(recipient, 0);
    }

    @Test
    void rejectsUnknownAccountsAndRollsBackADebitIfTheRecipientIsMissing() {
        String account = createAccount();
        String unknown = UUID.randomUUID().toString();
        deposit(account, 500);

        expectRequestError(() -> readBalance(unknown), HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND");
        expectRequestError(() -> postDeposit(unknown, Map.of("amountPaise", 100)),
                HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND");
        expectTransferError(unknown, account, 100, HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND");
        expectBalance(account, 500);
        expectTransferError(account, unknown, 100, HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND");
        expectBalance(account, 500);
    }

    @Test
    void enforcesBalanceLimitAndRollsBackAnOverflowingCredit() {
        String sender = createAccount();
        String full = createAccount();
        String empty = createAccount();
        deposit(sender, 500);
        deposit(full, Long.MAX_VALUE - 1);
        assertEquals(new AccountBalance(full, Long.MAX_VALUE), deposit(full, 1));

        expectRequestError(() -> postDeposit(full, Map.of("amountPaise", 1)),
                HttpStatus.CONFLICT, "BALANCE_LIMIT_EXCEEDED");
        expectBalance(full, Long.MAX_VALUE);
        expectTransferError(sender, full, 1, HttpStatus.CONFLICT, "BALANCE_LIMIT_EXCEEDED");
        expectBalance(sender, 500);
        expectBalance(full, Long.MAX_VALUE);

        assertEquals(HttpStatus.NO_CONTENT, transfer(full, empty, Long.MAX_VALUE).getStatusCode());
        expectBalance(full, 0);
        expectBalance(empty, Long.MAX_VALUE);
    }

    @Test
    void concurrentTransfersConserveMoneyAndDoNotOverdraw() throws Exception {
        String sender = createAccount();
        String recipient = createAccount();
        deposit(sender, 1_000);

        int workers = 8;
        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch start = new CountDownLatch(1);
        int successes = 0;
        try (ExecutorService clients = Executors.newFixedThreadPool(workers)) {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int attempt = 0; attempt < 20; attempt++) {
                results.add(clients.submit(() -> {
                    ready.countDown();
                    assertTrue(start.await(10, TimeUnit.SECONDS), "start signal timed out");
                    try {
                        assertEquals(HttpStatus.NO_CONTENT, transfer(sender, recipient, 100).getStatusCode());
                        return true;
                    } catch (HttpClientErrorException failure) {
                        expectError(failure, HttpStatus.CONFLICT, "INSUFFICIENT_FUNDS");
                        return false;
                    }
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS), "client workers did not reach the start gate");
            start.countDown();
            for (Future<Boolean> result : results) {
                if (result.get(15, TimeUnit.SECONDS)) {
                    successes++;
                }
            }
        }

        assertEquals(10, successes);
        long senderBalance = readBalance(sender).balancePaise();
        long recipientBalance = readBalance(recipient).balancePaise();
        assertEquals(0, senderBalance, "all funded transfers should complete with no overdraft");
        assertEquals(1_000, senderBalance + recipientBalance, "transfers must conserve the total balance");
    }

    private String createAccount() {
        ResponseEntity<AccountBalance> response = http.post().uri("/accounts")
                .retrieve().toEntity(AccountBalance.class);
        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        AccountBalance account = response.getBody();
        assertNotNull(account);
        assertNotNull(account.accountId());
        assertEquals(0, account.balancePaise());
        assertEquals(URI.create("/accounts/" + account.accountId() + "/balance"), response.getHeaders().getLocation());
        return account.accountId();
    }

    private AccountBalance deposit(String accountId, long amountPaise) {
        ResponseEntity<AccountBalance> response = postDeposit(accountId, Map.of("amountPaise", amountPaise));
        assertEquals(HttpStatus.OK, response.getStatusCode());
        AccountBalance balance = response.getBody();
        assertNotNull(balance);
        return balance;
    }

    private ResponseEntity<AccountBalance> postDeposit(String accountId, Object body) {
        return http.post().uri("/accounts/{id}/deposits", accountId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve().toEntity(AccountBalance.class);
    }

    private ResponseEntity<String> transfer(String sender, String recipient, Object amountPaise) {
        return postTransfer(Map.of("fromAccountId", sender, "toAccountId", recipient, "amountPaise", amountPaise));
    }

    private ResponseEntity<String> postTransfer(Object body) {
        return http.post().uri("/transfers")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve().toEntity(String.class);
    }

    private void expectTransferError(String sender, String recipient, Object amount, HttpStatus status, String code) {
        expectRequestError(() -> transfer(sender, recipient, amount), status, code);
    }

    private static void expectRequestError(Executable request, HttpStatus status, String code) {
        expectError(assertThrows(HttpClientErrorException.class, request), status, code);
    }

    private static void expectError(HttpClientErrorException failure, HttpStatus status, String code) {
        assertEquals(status, failure.getStatusCode());
        JsonNode error = failure.getResponseBodyAs(JsonNode.class);
        assertNotNull(error);
        assertEquals(code, error.path("code").stringValue());
    }

    private void expectBalance(String accountId, long balancePaise) {
        assertEquals(new AccountBalance(accountId, balancePaise), readBalance(accountId));
    }

    private AccountBalance readBalance(String accountId) {
        ResponseEntity<AccountBalance> response = http.get().uri("/accounts/{id}/balance", accountId)
                .retrieve().toEntity(AccountBalance.class);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        AccountBalance balance = response.getBody();
        assertNotNull(balance);
        return balance;
    }
}
