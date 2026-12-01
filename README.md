# Wallet API

REST API for creating accounts, depositing and transferring integer paise, and reading balances. Built with Java 21, Spring MVC, and SQLite.

## Run and test

Install JDK 21 and run these commands from the project directory.

| | Windows PowerShell | macOS or Linux |
| --- | --- | --- |
| Start the API | `.\gradlew.bat bootRun` | `./gradlew bootRun` |
| Run the tests | `.\gradlew.bat test` | `./gradlew test` |

The API starts at `http://localhost:8080` and keeps balances in `wallet.db` across restarts.

## API

| Method and path | JSON body | Success |
| --- | --- | --- |
| `POST /accounts` | None | `201` with the new account and a zero balance |
| `POST /accounts/{accountId}/deposits` | `{"amountPaise":1250}` | `200` with the updated balance |
| `GET /accounts/{accountId}/balance` | None | `200` with the current balance |
| `POST /transfers` | `{"fromAccountId":"sender-id","toAccountId":"recipient-id","amountPaise":1250}` | `204` |

Account responses contain `accountId` and `balancePaise`. Send amounts as positive signed 64-bit JSON integers. Errors include `code` and `message`. Invalid requests return `400`, unknown accounts return `404`, and insufficient funds or balance overflow return `409`.

## Why I built it this way

- I store money as integer paise so each addition and subtraction is exact.
- In `WalletService.java`, the transfer starts with an `UPDATE` that checks `balance_paise >= :amount`. The check and debit happen together, so two requests can't both spend the same funds. The credit runs in the same transaction. If it fails, the debit rolls back.
- I chose SQLite because the file survives a restart and there's no database server to set up. SQLite allows one writer at a time. The default busy timeout in `sqlite-jdbc` 3.51.1.0 is 3,000 ms, which lets a competing writer wait for the lock.
- `409 INSUFFICIENT_FUNDS` means the transfer request is valid but the sender's current balance can't cover it.

## How I checked it

- `TransferIntegrationTest.java` has eight HTTP tests that run against a temporary SQLite database. I reran the concurrency test three times with Codex. Each run checked that 10 of 20 competing transfers succeeded, 10 returned `409 INSUFFICIENT_FUNDS`, and the total stayed at 1,000 paise.
- I asked Codex to remove the debit guard in a temporary copy and run the overdraft test. SQLite still blocked the negative balance, and the test caught the API returning `500` where it expected `409`. The wallet code keeps the guard.
- A restart check read the same two balances, 250 and 1,000 paise, from a new process using the same SQLite file.

## How I used Codex

I picked Java because it's the stack I know and Spring MVC because SQLite's JDBC calls are blocking. The service uses `JdbcClient` with plain SQL so I can read the overdraft check directly in the debit query. Codex implemented the endpoints and tests in steps, and I tried the API in PowerShell between steps.

My first manual check showed account creation and a deposit. I pushed back because I wanted to see both balances after a successful transfer and again after a refusal. I also asked Codex to check concurrent transfers, restart persistence, and whether the overdraft test would catch a broken debit guard.

## One thing I'd change

I'd add idempotency keys to deposits and transfers, storing each key and its result in the same transaction as the balance change. Retrying after a timeout could then return the original result without moving money again.
