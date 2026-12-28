# Lend-Yathra

A wallet and personal-loan backend, built as a side project to learn how real fintech systems behave:
concurrency, idempotency, ledgers and payment flows.

It's a work in progress. Right now it's a wallet service on a double-entry ledger: create a wallet,
transfer between wallets, and read a transaction history. Loans, auth and the payment gateway are not here yet.

## Layout

| Module | What it is |
|---|---|
| `wallet-app` | The main service (Spring Boot, Postgres, Flyway). |
| `mock-gateway` | Stand-in for the outside payment network. Just a skeleton for now. |

## Stack

Java 21, Spring Boot 4.2, Spring Data JPA (Hibernate 7), Postgres 16, Flyway,
Testcontainers, jqwik, Maven (wrapper included).

## Running it

You need JDK 21+ and Docker.

```bash
cp .env.example .env        # then fill in the database user and password
docker compose up -d        # starts Postgres

set -a; . ./.env; set +a    # export the DB_* variables for the app
./mvnw -pl wallet-app spring-boot:run
```

The app listens on `http://localhost:8080`.

If `JAVA_HOME` isn't already a JDK 21, point it at one first, since the build needs it.

## Tests

```bash
./mvnw test
```

The integration tests start their own Postgres through Testcontainers, so Docker has to be running.
They don't need `.env`.

Property tests (jqwik) run random sequences of movements against the posting logic and check the books still agree.

## API

Transfers and adjustments need an `Idempotency-Key` header, so a retried request can't apply twice.

| Method | Path | |
|---|---|---|
| `POST` | `/wallets` | Create a wallet for a user (`{"userId": "<uuid>"}`) |
| `GET` | `/wallets/{id}/balance` | Current balance |
| `POST` | `/transfers` | Move money between two wallets |
| `GET` | `/wallets/{id}/transactions` | Paged history, newest first |
| `POST` | `/admin/wallets/{id}/adjustments` | Manual correction (`{"direction": "CREDIT", "amount": 100.50, "reason": "..."}`) |

Customers can't add or remove money on their own. Until deposits and withdrawals arrive with the payment
gateway, an adjustment is the only way in or out. There's no auth yet, so the admin endpoint is open to anyone
who can reach the app.

Errors come back in one shape: `{"code": "...", "message": "...", "timestamp": "..."}`.

## How the money handling works

- Amounts are `NUMERIC(19,2)` in Postgres and `BigDecimal` in code, never floats.
- Every movement is a journal entry whose debits equal its credits. A transfer debits one wallet and credits
  the other; an adjustment moves money between a wallet and the platform's `ADJUSTMENTS` account.
- Postgres enforces the ledger rules itself: entries must balance, they can't be updated or deleted, and each
  business operation posts only once.
- Wallets keep a cached balance, updated in the same transaction as the postings. Writes lock the wallet row,
  and a transfer locks both wallets in id order, so two opposite transfers can't deadlock.
- The platform's own accounts are never locked and cache no balance. Nearly every movement would queue on them,
  so their balance is summed from the postings.
- A reconciliation job runs every 15 minutes and checks that total debits equal total credits and that every
  wallet's cached balance matches its postings. It logs any drift and doesn't try to fix it.
- Reusing an `Idempotency-Key` with the same request returns the original result. Reusing it with a different
  request is a 409.
