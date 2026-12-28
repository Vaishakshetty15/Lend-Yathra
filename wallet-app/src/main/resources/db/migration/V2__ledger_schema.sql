-- Double-entry ledger. Nothing writes to it yet; wallets/transactions stay as they are for now.

CREATE TABLE accounts (
  id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  code        VARCHAR(40),                       -- set for system accounts
  wallet_id   UUID REFERENCES wallets(id),       -- set for customer wallet accounts
  type        VARCHAR(16) NOT NULL,              -- ASSET/EXPENSE are debit-normal, LIABILITY/INCOME credit-normal
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uq_account_code   UNIQUE (code),
  CONSTRAINT uq_account_wallet UNIQUE (wallet_id),
  CONSTRAINT ck_account_type   CHECK (type IN ('ASSET','LIABILITY','INCOME','EXPENSE')),
  CONSTRAINT ck_account_owner  CHECK ((code IS NULL) <> (wallet_id IS NULL)),
  -- a customer's balance is money we owe them
  CONSTRAINT ck_wallet_account_liability CHECK (wallet_id IS NULL OR type = 'LIABILITY')
);

INSERT INTO accounts (code, type) VALUES
  ('BANK_SETTLEMENT',    'ASSET'),
  ('PAYOUTS_IN_TRANSIT', 'LIABILITY'),
  ('LOAN_RECEIVABLE',    'ASSET'),
  ('INTEREST_INCOME',    'INCOME'),
  ('FEE_INCOME',         'INCOME'),
  ('GST_PAYABLE',        'LIABILITY'),
  ('SUSPENSE',           'LIABILITY'),
  ('ADJUSTMENTS',        'EXPENSE');

CREATE TABLE journal_entries (
  id           UUID PRIMARY KEY,
  source_type  VARCHAR(32) NOT NULL,   -- the business operation, e.g. TRANSFER
  source_id    UUID NOT NULL,
  purpose      VARCHAR(32) NOT NULL,   -- which movement of that operation, e.g. a payout and its reversal
  description  VARCHAR(255),
  created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
  created_xid  XID8 NOT NULL DEFAULT pg_current_xact_id(),  -- postings may only be added by this transaction
  CONSTRAINT uq_journal_source UNIQUE (source_type, source_id, purpose)  -- an operation posts once
);

CREATE TABLE postings (
  id                UUID PRIMARY KEY,
  journal_entry_id  UUID NOT NULL REFERENCES journal_entries(id),
  account_id        UUID NOT NULL REFERENCES accounts(id),
  direction         VARCHAR(6) NOT NULL,
  amount            NUMERIC(19,2) NOT NULL,
  balance_after     NUMERIC(19,2),   -- wallet accounts only; system accounts keep no running balance
  created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT ck_posting_direction CHECK (direction IN ('DEBIT','CREDIT')),
  CONSTRAINT ck_posting_amount    CHECK (amount > 0),
  CONSTRAINT ck_posting_bal_after CHECK (balance_after >= 0)
);
CREATE INDEX idx_posting_entry ON postings (journal_entry_id);
CREATE INDEX idx_posting_account_history ON postings (account_id, created_at DESC, id DESC);

-- ---- append-only: corrections are new entries, never edits ----

CREATE FUNCTION ledger_reject_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION '% is append-only, % is not allowed', TG_TABLE_NAME, TG_OP
    USING ERRCODE = 'restrict_violation';
END $$;

CREATE TRIGGER trg_journal_append_only BEFORE UPDATE OR DELETE ON journal_entries
  FOR EACH ROW EXECUTE FUNCTION ledger_reject_change();
CREATE TRIGGER trg_journal_no_truncate BEFORE TRUNCATE ON journal_entries
  FOR EACH STATEMENT EXECUTE FUNCTION ledger_reject_change();
CREATE TRIGGER trg_posting_append_only BEFORE UPDATE OR DELETE ON postings
  FOR EACH ROW EXECUTE FUNCTION ledger_reject_change();
CREATE TRIGGER trg_posting_no_truncate BEFORE TRUNCATE ON postings
  FOR EACH STATEMENT EXECUTE FUNCTION ledger_reject_change();

-- A committed entry is closed: otherwise a balanced pair of postings could be slipped into it later.
CREATE FUNCTION ledger_reject_late_posting() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF EXISTS (SELECT 1 FROM journal_entries
             WHERE id = NEW.journal_entry_id AND created_xid <> pg_current_xact_id()) THEN
    RAISE EXCEPTION 'journal entry % is already committed', NEW.journal_entry_id
      USING ERRCODE = 'restrict_violation';
  END IF;
  RETURN NEW;
END $$;

CREATE TRIGGER trg_posting_same_tx BEFORE INSERT ON postings
  FOR EACH ROW EXECUTE FUNCTION ledger_reject_late_posting();

-- ---- debits = credits, checked at commit so an entry can be built row by row ----

CREATE FUNCTION ledger_check_balanced() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  entry_id UUID;
  lines    BIGINT;
  diff     NUMERIC;
BEGIN
  IF TG_TABLE_NAME = 'postings' THEN entry_id := NEW.journal_entry_id; ELSE entry_id := NEW.id; END IF;

  SELECT count(*), COALESCE(sum(CASE WHEN direction = 'DEBIT' THEN amount ELSE -amount END), 0)
    INTO lines, diff
    FROM postings WHERE journal_entry_id = entry_id;

  IF lines = 0 OR diff <> 0 THEN
    RAISE EXCEPTION 'journal entry % is not balanced: % postings, debits - credits = %', entry_id, lines, diff
      USING ERRCODE = 'check_violation';
  END IF;
  RETURN NULL;
END $$;

CREATE CONSTRAINT TRIGGER trg_posting_balanced AFTER INSERT ON postings
  DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION ledger_check_balanced();
-- covers an entry inserted with no postings at all
CREATE CONSTRAINT TRIGGER trg_journal_balanced AFTER INSERT ON journal_entries
  DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION ledger_check_balanced();
