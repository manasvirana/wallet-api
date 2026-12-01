# Wallet API

REST API for creating accounts, depositing and transferring integer paise, and reading balances. Built with Java 21, Spring MVC, and SQLite.

## Run and test

Install JDK 21 and run these commands from the project directory.

| | Windows PowerShell | macOS or Linux |
|---|---|---|
| Start the API | `.\gradlew.bat bootRun` | `./gradlew bootRun` |
| Run the tests | `.\gradlew.bat test` | `./gradlew test` |

The API starts at http://localhost:8080 and keeps balances in `wallet.db` across restarts.

## API

| Method and path | JSON body | Success |
|---|---|---|
| `POST /accounts` | None | 201 with the new account and a zero balance |
| `POST /accounts/{accountId}/deposits` | `{"amountPaise":1250}` | 200 with the updated balance |
| `GET /accounts/{accountId}/balance` | None | 200 with the current balance |
| `POST /transfers` | `{"fromAccountId":"sender-id","toAccountId":"recipient-id","amountPaise":1250}` | 204 |

Account responses contain `accountId` and `balancePaise`. Send amounts as positive signed 64-bit JSON integers. Errors include `code` and `message`. Invalid requests return 400, unknown accounts return 404, and insufficient funds or balance overflow return 409.

## Why I built it this way

- **Integer paise.** Each addition and subtraction is exact, with no floating point error.
- **Atomic transfer.** In `WalletService.java`, the transfer starts with an `UPDATE` that checks `balance_paise >= :amount`. The check and debit happen together, so two requests can't both spend the same funds. The credit runs in the same transaction, and if it fails, the debit rolls back.
- **Guard plus constraint.** The table also refuses a negative balance. That is a backstop. The guard in the query is what gives a clean 409 instead of a database error.
- **SQLite.** The file survives a restart and there's no database server to set up. SQLite allows one writer at a time, and the default busy timeout in sqlite-jdbc 3.51.1.0 is 3,000 ms, so a competing writer waits for the lock.
- **409 INSUFFICIENT_FUNDS.** The transfer request is valid, but the sender's current balance can't cover it.

## How I checked it

- `TransferIntegrationTest.java` has eight HTTP tests that run against a temporary SQLite database. In the concurrent test, 10 of 20 competing transfers succeeded, 10 returned 409 INSUFFICIENT_FUNDS, and the total stayed at 1,000 paise.
- I asked Codex to remove the debit guard in a temporary copy and run the overdraft test. SQLite's constraint still blocked the negative balance, but the test caught the API returning 500 where it expected 409. The real code keeps the guard.
- A restart check read the same two balances, 250 and 1,000 paise, from a new process using the same SQLite file.

## How I used Codex

**Design first, then prompts.** Before opening Codex I decided the shape: integer paise, one transaction per transfer, a conditional debit (`WHERE balance_paise >= ?`) instead of read-then-write, and 409 for insufficient funds. I chose Java and Spring MVC because I know them well and SQLite's JDBC calls are blocking. The service uses `JdbcClient` with plain SQL so the overdraft check is visible in the query.

**Small steps.** Codex built it in stages (scaffold, endpoints, transfer, tests). I approved each command, read each diff, and ran the API myself in PowerShell between steps instead of trusting its summary.

**Pushing back.** My first manual check only showed account creation and a deposit, so I asked to see both balances after a successful transfer and again after a refusal.

**Asking for proof.** I didn't accept "tests pass." I asked Codex to rerun the concurrency test several times, to prove balances survive a restart, and to remove the debit guard in a temporary copy to see whether my overdraft test would fail. It did, and it also showed the API returning 500 instead of 409. That is why the guard and the database constraint both exist.

## One thing I'd change

I'd add idempotency keys to deposits and transfers. A client that retries after a timeout can't tell whether the first request worked, so it could move money twice.

How I'd do it: accept an Idempotency-Key header and add a table with the key, a hash of the request body and the stored response. Inside the same transaction as the balance change, insert the key first. If it already exists with the same body, return the stored response and move nothing. If it exists with a different body, return 422. Because the key and the balance change commit together, a crash can't leave one without the other.

How I'd test it: send the same transfer twice and check the balance moved once, then send 10 identical requests at the same time and check one effect.

Not deployed. I skipped a live URL to stay near the hour. I ruled out Render's free tier because its disk resets on restart, which would wipe balances. To host it, I'd use a small server with a persistent volume.
