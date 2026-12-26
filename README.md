# Lend-Yathra

A wallet and personal-loan backend, built as a side project to learn how real fintech systems behave:
concurrency, idempotency, ledgers and payment flows.

It's a work in progress. Right now it's a wallet service: create a wallet, move money in and out,
transfer between wallets, and read a transaction history. Loans, auth and the payment gateway are not here yet.

## Layout

| Module | What it is |
|---|---|
| `wallet-app` | The main service (Spring Boot, Postgres, Flyway). |
| `mock-gateway` | Stand-in for the outside payment network. Just a skeleton for now. |

## Stack

Java 21, Spring Boot 4.2, Spring Data JPA (Hibernate 7), Postgres 16, Flyway,
Testcontainers, Maven (wrapper included).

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

## API

Every credit, debit and transfer needs an `Idempotency-Key` header, so a retried request can't apply twice.

| Method | Path | |
|---|---|---|
| `POST` | `/wallets` | Create a wallet for a user (`{"userId": "<uuid>"}`) |
| `GET` | `/wallets/{id}/balance` | Current balance |
| `POST` | `/wallets/{id}/credit` | Add money (`{"amount": 100.50}`) |
| `POST` | `/wallets/{id}/debit` | Take money out |
| `POST` | `/transfers` | Move money between two wallets |
| `GET` | `/wallets/{id}/transactions` | Paged history, newest first |

Errors come back in one shape: `{"code": "...", "message": "...", "timestamp": "..."}`.

## How the money handling works

- Amounts are `NUMERIC(19,2)` in Postgres and `BigDecimal` in code, never floats.
- Writes lock the wallet row (`SELECT ... FOR UPDATE`). A transfer locks both wallets in one query ordered by id,
  so two opposite transfers can't deadlock.
- Reusing an `Idempotency-Key` with the same request returns the original result. Reusing it with a different
  request is a 409.
- The transaction history is append-only, and each row records the balance after it.
- The database backs the rules up with constraints, such as a non-negative balance.
