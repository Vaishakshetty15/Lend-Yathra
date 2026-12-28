-- Money now moves through the double-entry ledger. These tables record the business operations
-- (and their idempotency keys); the money itself is only in journal_entries/postings.
-- The old `transactions` table is no longer written or read. It is kept so no history is destroyed.

CREATE TABLE transfers (
  id               UUID PRIMARY KEY,
  from_wallet_id   UUID NOT NULL REFERENCES wallets(id),
  to_wallet_id     UUID NOT NULL REFERENCES wallets(id),
  amount           NUMERIC(19,2) NOT NULL,
  idempotency_key  VARCHAR(100) NOT NULL,
  created_at       TIMESTAMPTZ NOT NULL,
  CONSTRAINT ck_transfer_amount   CHECK (amount > 0),
  CONSTRAINT ck_transfer_not_self CHECK (from_wallet_id <> to_wallet_id),
  CONSTRAINT uq_transfer_idem     UNIQUE (from_wallet_id, idempotency_key)
);

CREATE TABLE adjustments (
  id               UUID PRIMARY KEY,
  wallet_id        UUID NOT NULL REFERENCES wallets(id),
  direction        VARCHAR(6) NOT NULL,          -- CREDIT adds to the wallet, DEBIT takes from it
  amount           NUMERIC(19,2) NOT NULL,
  reason           VARCHAR(255) NOT NULL,
  idempotency_key  VARCHAR(100) NOT NULL,
  created_at       TIMESTAMPTZ NOT NULL,
  CONSTRAINT ck_adjustment_direction CHECK (direction IN ('DEBIT','CREDIT')),
  CONSTRAINT ck_adjustment_amount    CHECK (amount > 0),
  CONSTRAINT ck_adjustment_reason    CHECK (btrim(reason) <> ''),
  CONSTRAINT uq_adjustment_idem      UNIQUE (wallet_id, idempotency_key)
);

-- ---- opening balances: existing money gets a ledger entry, against ADJUSTMENTS ----

INSERT INTO accounts (wallet_id, type)
SELECT id, 'LIABILITY' FROM wallets WHERE balance > 0
ON CONFLICT (wallet_id) DO NOTHING;

INSERT INTO journal_entries (id, source_type, source_id, purpose, description)
SELECT gen_random_uuid(), 'OPENING_BALANCE', id, 'MAIN', 'balance carried over from the single-entry ledger'
FROM wallets WHERE balance > 0;

INSERT INTO postings (id, journal_entry_id, account_id, direction, amount)
SELECT gen_random_uuid(), e.id, (SELECT id FROM accounts WHERE code = 'ADJUSTMENTS'), 'DEBIT', w.balance
FROM journal_entries e JOIN wallets w ON w.id = e.source_id
WHERE e.source_type = 'OPENING_BALANCE';

INSERT INTO postings (id, journal_entry_id, account_id, direction, amount, balance_after)
SELECT gen_random_uuid(), e.id, a.id, 'CREDIT', w.balance, w.balance
FROM journal_entries e JOIN wallets w ON w.id = e.source_id JOIN accounts a ON a.wallet_id = w.id
WHERE e.source_type = 'OPENING_BALANCE';
