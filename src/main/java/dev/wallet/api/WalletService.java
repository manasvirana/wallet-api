package dev.wallet.api;

import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static dev.wallet.api.WalletException.Code.ACCOUNT_NOT_FOUND;
import static dev.wallet.api.WalletException.Code.BALANCE_LIMIT_EXCEEDED;
import static dev.wallet.api.WalletException.Code.INSUFFICIENT_FUNDS;
import static dev.wallet.api.WalletException.Code.SAME_ACCOUNT;

@Service
public class WalletService {

    private final JdbcClient jdbc;

    public WalletService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public AccountBalance createAccount() {
        String accountId = UUID.randomUUID().toString();
        long balance = jdbc.sql("INSERT INTO accounts (id) VALUES (:id) RETURNING balance_paise")
                .param("id", accountId)
                .query(Long.class)
                .single();
        return new AccountBalance(accountId, balance);
    }

    public AccountBalance getBalance(String accountId) {
        long balance = findBalance(accountId).orElseThrow(WalletService::accountNotFound);
        return new AccountBalance(accountId, balance);
    }

    @Transactional
    public AccountBalance deposit(String accountId, long amountPaise) {
        requirePositiveAmount(amountPaise);
        return new AccountBalance(accountId, credit(accountId, amountPaise));
    }

    @Transactional
    public void transfer(String fromAccountId, String toAccountId, long amountPaise) {
        requirePositiveAmount(amountPaise);
        if (fromAccountId.equals(toAccountId)) {
            throw new WalletException(SAME_ACCOUNT, "Choose two different accounts.");
        }

        int debited = jdbc.sql("""
                        UPDATE accounts
                        SET balance_paise = balance_paise - :amount
                        WHERE id = :id AND balance_paise >= :amount
                        """)
                .param("id", fromAccountId)
                .param("amount", amountPaise)
                .update();

        if (debited == 0) {
            if (findBalance(fromAccountId).isEmpty() || findBalance(toAccountId).isEmpty()) {
                throw accountNotFound();
            }
            throw new WalletException(INSUFFICIENT_FUNDS, "The sending account has insufficient funds.");
        }
        credit(toAccountId, amountPaise);
    }

    private long credit(String accountId, long amountPaise) {
        Optional<Long> balance = jdbc.sql("""
                        UPDATE accounts
                        SET balance_paise = balance_paise + :amount
                        WHERE id = :id AND balance_paise <= :maximumStartingBalance
                        RETURNING balance_paise
                        """)
                .param("id", accountId)
                .param("amount", amountPaise)
                .param("maximumStartingBalance", Long.MAX_VALUE - amountPaise)
                .query(Long.class)
                .optional();

        if (balance.isPresent()) {
            return balance.get();
        }
        if (findBalance(accountId).isEmpty()) {
            throw accountNotFound();
        }
        throw new WalletException(BALANCE_LIMIT_EXCEEDED, "The resulting balance would exceed the maximum.");
    }

    private static void requirePositiveAmount(long amountPaise) {
        if (amountPaise <= 0) {
            throw WalletException.invalidAmount();
        }
    }

    private Optional<Long> findBalance(String accountId) {
        return jdbc.sql("SELECT balance_paise FROM accounts WHERE id = :id")
                .param("id", accountId)
                .query(Long.class)
                .optional();
    }

    private static WalletException accountNotFound() {
        return new WalletException(ACCOUNT_NOT_FOUND, "The account does not exist.");
    }
}
