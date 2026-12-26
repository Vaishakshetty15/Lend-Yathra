CREATE TABLE wallets (
  id          UUID PRIMARY KEY,
  user_id     UUID NOT NULL,
  balance     NUMERIC(19,2) NOT NULL DEFAULT 0,
  version     BIGINT NOT NULL DEFAULT 0,
  created_at  TIMESTAMPTZ NOT NULL,
  updated_at  TIMESTAMPTZ NOT NULL,
  CONSTRAINT uq_wallet_user UNIQUE (user_id),
  CONSTRAINT ck_balance_non_negative CHECK (balance >= 0)
);

-- Append-only ledger: application code only ever INSERTs.
CREATE TABLE transactions (
  id                     UUID PRIMARY KEY,
  wallet_id              UUID NOT NULL REFERENCES wallets(id),
  type                   VARCHAR(16) NOT NULL,
  amount                 NUMERIC(19,2) NOT NULL,
  balance_after          NUMERIC(19,2) NOT NULL,
  transfer_id            UUID,
  counterparty_wallet_id UUID REFERENCES wallets(id),
  idempotency_key        VARCHAR(100),
  created_at             TIMESTAMPTZ NOT NULL,
  CONSTRAINT ck_type      CHECK (type IN ('CREDIT','DEBIT','TRANSFER_IN','TRANSFER_OUT')),
  CONSTRAINT ck_amount    CHECK (amount > 0),
  CONSTRAINT ck_bal_after CHECK (balance_after >= 0),
  -- only TRANSFER_IN has no key (the sender's TRANSFER_OUT row carries it)
  CONSTRAINT ck_idem_key  CHECK ((type = 'TRANSFER_IN') = (idempotency_key IS NULL)),
  -- transfer rows carry transfer id + counterparty; other rows carry neither
  CONSTRAINT ck_transfer  CHECK ((type IN ('TRANSFER_IN','TRANSFER_OUT'))
                                 = (transfer_id IS NOT NULL AND counterparty_wallet_id IS NOT NULL)),
  CONSTRAINT ck_not_self  CHECK (counterparty_wallet_id IS DISTINCT FROM wallet_id),
  CONSTRAINT uq_wallet_idem UNIQUE (wallet_id, idempotency_key)  -- NULLs never collide in Postgres
);
CREATE INDEX idx_tx_wallet_history ON transactions (wallet_id, created_at DESC, id DESC);
CREATE INDEX idx_tx_transfer ON transactions (transfer_id) WHERE transfer_id IS NOT NULL;
