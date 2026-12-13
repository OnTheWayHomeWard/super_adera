-- payment-service: money that mini apps take from users by card, kept in a double-entry ledger per (app, currency),
-- released to the app after a holding period, and paid out to the partner on request after staff approval.
-- All amounts are in MINOR units (cents, santim) as BIGINT. Currencies: USD, ETB.

-- ---- settings (one row; staff edit it) ---------------------------------------------------------------------------------
CREATE TABLE payment_settings (
    id                    SMALLINT    PRIMARY KEY CHECK (id = 1),
    stripe_enabled        BOOLEAN     NOT NULL DEFAULT TRUE,
    payments_kill_all     BOOLEAN     NOT NULL DEFAULT FALSE,     -- emergency stop: no new payment, no checkout
    hold_days             INT         NOT NULL DEFAULT 7 CHECK (hold_days BETWEEN 0 AND 90),
    fee_bps               JSONB       NOT NULL DEFAULT '{"USD": {"card": 500}, "ETB": {"card": 500}}'::jsonb,  -- 500 bps = 5%
    min_withdrawal_minor  JSONB       NOT NULL DEFAULT '{"USD": 2000, "ETB": 50000}'::jsonb,
    updated_by            UUID,
    updated_at            TIMESTAMPTZ NOT NULL DEFAULT now()
);
INSERT INTO payment_settings (id) VALUES (1);

-- ---- banks partners can be paid to in ETB (staff keep the list) ------------------------------------------------------
CREATE TABLE bank (
    id                      UUID         PRIMARY KEY,
    code                    VARCHAR(30)  NOT NULL UNIQUE,
    name                    JSONB        NOT NULL,                 -- {"en": "...", "am": "..."}
    account_number_pattern  VARCHAR(200) NOT NULL,                 -- a regex the whole account number must match
    account_number_hint     VARCHAR(200),
    visible                 BOOLEAN      NOT NULL DEFAULT TRUE,
    logo_url                VARCHAR(500),
    created_at              TIMESTAMPTZ  NOT NULL,
    updated_at              TIMESTAMPTZ  NOT NULL
);

-- ---- payments --------------------------------------------------------------------------------------------------------
CREATE TABLE payment (
    id                  UUID         PRIMARY KEY,
    app_id              UUID         NOT NULL,
    environment         VARCHAR(4)   NOT NULL,                     -- DEV | PROD (the deployment that took it)
    key_id              VARCHAR(80),
    user_id             UUID         NOT NULL,                     -- never shown to partners (they know the alias)
    user_alias          VARCHAR(80)  NOT NULL,
    order_ref           VARCHAR(100) NOT NULL,
    description         JSONB,
    metadata            JSONB,
    amount              BIGINT       NOT NULL CHECK (amount > 0),
    currency            VARCHAR(3)   NOT NULL CHECK (currency IN ('USD', 'ETB')),
    method              VARCHAR(10),                               -- card
    fee_bps             INT          NOT NULL CHECK (fee_bps BETWEEN 0 AND 10000),
    fee                 BIGINT,                                    -- set when it succeeds
    net                 BIGINT,
    status              VARCHAR(16)  NOT NULL,                     -- CREATED REQUIRES_ACTION PROCESSING SUCCEEDED FAILED EXPIRED
    idempotency_key     VARCHAR(100) NOT NULL,
    request_hash        VARCHAR(64)  NOT NULL,
    provider            VARCHAR(10),                               -- stripe
    provider_intent_id  VARCHAR(100) UNIQUE,
    card_brand          VARCHAR(20),
    card_last4          VARCHAR(4),
    failure_code        VARCHAR(60),
    failure_message     VARCHAR(300),
    expires_at          TIMESTAMPTZ  NOT NULL,
    paid_at             TIMESTAMPTZ,
    available_at        TIMESTAMPTZ,                               -- paid_at + hold days: when the net moves pending -> available
    released_at         TIMESTAMPTZ,                               -- when it did
    created_at          TIMESTAMPTZ  NOT NULL,
    updated_at          TIMESTAMPTZ  NOT NULL,
    UNIQUE (app_id, idempotency_key)
);
CREATE INDEX idx_payment_app_created ON payment (app_id, created_at DESC, id DESC);
CREATE INDEX idx_payment_created ON payment (created_at DESC, id DESC);
CREATE INDEX idx_payment_release_due ON payment (available_at) WHERE status = 'SUCCEEDED' AND released_at IS NULL;
CREATE INDEX idx_payment_open ON payment (expires_at) WHERE status IN ('CREATED', 'REQUIRES_ACTION', 'PROCESSING');

-- ---- ledger ----------------------------------------------------------------------------------------------------------
-- Accounts. App accounts (app_id set): APP_PENDING (paid, still on hold), APP_AVAILABLE (may be withdrawn), APP_RESERVED
-- (asked for in a withdrawal), APP_PAID_OUT (what has left us for the partner). System accounts (app_id NULL), per currency:
-- PROVIDER_CLEARING (what the card provider owes / holds for us) and ADERA_FEES (our income).
-- balance is a cache of the entries, maintained in the same transaction under a row lock; normal_side says which side
-- increases it (D for the clearing asset, C for what we owe apps and our fee income).
CREATE TABLE ledger_account (
    id           BIGSERIAL   PRIMARY KEY,
    app_id       UUID,
    currency     VARCHAR(3)  NOT NULL CHECK (currency IN ('USD', 'ETB')),
    kind         VARCHAR(20) NOT NULL CHECK (kind IN ('APP_PENDING', 'APP_AVAILABLE', 'APP_RESERVED', 'APP_PAID_OUT', 'PROVIDER_CLEARING', 'ADERA_FEES')),
    normal_side  CHAR(1)     NOT NULL CHECK (normal_side IN ('D', 'C')),
    balance      BIGINT      NOT NULL DEFAULT 0,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK ((kind LIKE 'APP\_%') = (app_id IS NOT NULL)),
    -- an app can never owe us: nothing may push these below zero (a withdrawal larger than the balance fails here even if code is wrong)
    CHECK (kind NOT IN ('APP_PENDING', 'APP_AVAILABLE', 'APP_RESERVED') OR balance >= 0)
);
CREATE UNIQUE INDEX uq_ledger_account ON ledger_account (COALESCE(app_id, '00000000-0000-0000-0000-000000000000'::uuid), currency, kind);

-- One business event = one journal; its entries always balance (debits = credits), checked at commit by a trigger below.
CREATE TABLE ledger_journal (
    id             UUID        PRIMARY KEY,
    kind           VARCHAR(30) NOT NULL,      -- PAYMENT_SUCCEEDED HOLD_RELEASED WITHDRAWAL_RESERVED WITHDRAWAL_RETURNED WITHDRAWAL_PAID
    app_id         UUID,
    currency       VARCHAR(3)  NOT NULL,
    payment_id     UUID,
    withdrawal_id  UUID,
    memo           VARCHAR(200),
    created_by     UUID,
    created_at     TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_journal_app ON ledger_journal (app_id, currency, created_at);
-- a payment's money is recorded once, and released once
CREATE UNIQUE INDEX uq_journal_payment_kind ON ledger_journal (payment_id, kind) WHERE payment_id IS NOT NULL;

CREATE TABLE ledger_entry (
    id             BIGSERIAL   PRIMARY KEY,
    journal_id     UUID        NOT NULL REFERENCES ledger_journal (id),
    account_id     BIGINT      NOT NULL REFERENCES ledger_account (id),
    direction      CHAR(1)     NOT NULL CHECK (direction IN ('D', 'C')),
    amount         BIGINT      NOT NULL CHECK (amount > 0),
    balance_after  BIGINT      NOT NULL,                           -- the account's balance right after this entry (statements)
    created_at     TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_entry_account ON ledger_entry (account_id, id);
CREATE INDEX idx_entry_journal ON ledger_entry (journal_id);

-- Append-only: journals and entries are never changed or deleted. Corrections are new journals.
-- The only exception is a deliberate maintenance purge (removing a throw-away test app in the dev stack), which must
-- set the session variable adera.ledger_purge = 'on' first; payment-service itself never does.
CREATE FUNCTION ledger_append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' AND current_setting('adera.ledger_purge', true) = 'on' THEN
        RETURN OLD;
    END IF;
    RAISE EXCEPTION 'ledger is append-only: % on % is not allowed', TG_OP, TG_TABLE_NAME;
END $$;
CREATE TRIGGER trg_journal_append_only BEFORE UPDATE OR DELETE ON ledger_journal FOR EACH ROW EXECUTE FUNCTION ledger_append_only();
CREATE TRIGGER trg_entry_append_only BEFORE UPDATE OR DELETE ON ledger_entry FOR EACH ROW EXECUTE FUNCTION ledger_append_only();

CREATE FUNCTION ledger_no_truncate() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'ledger is append-only: TRUNCATE on % is not allowed', TG_TABLE_NAME;
END $$;
CREATE TRIGGER trg_journal_no_truncate BEFORE TRUNCATE ON ledger_journal FOR EACH STATEMENT EXECUTE FUNCTION ledger_no_truncate();
CREATE TRIGGER trg_entry_no_truncate BEFORE TRUNCATE ON ledger_entry FOR EACH STATEMENT EXECUTE FUNCTION ledger_no_truncate();

-- Double entry: at commit, every journal touched must have debits = credits, in one currency.
CREATE FUNCTION ledger_journal_balanced() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    d BIGINT;
    c BIGINT;
    currencies INT;
BEGIN
    SELECT COALESCE(SUM(e.amount) FILTER (WHERE e.direction = 'D'), 0), COALESCE(SUM(e.amount) FILTER (WHERE e.direction = 'C'), 0),
           COUNT(DISTINCT a.currency)
      INTO d, c, currencies
      FROM ledger_entry e JOIN ledger_account a ON a.id = e.account_id
     WHERE e.journal_id = NEW.journal_id;
    IF d <> c THEN
        RAISE EXCEPTION 'ledger journal % does not balance: debits % credits %', NEW.journal_id, d, c;
    END IF;
    IF currencies > 1 THEN
        RAISE EXCEPTION 'ledger journal % mixes currencies', NEW.journal_id;
    END IF;
    RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER trg_entry_balanced AFTER INSERT ON ledger_entry DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION ledger_journal_balanced();

-- ---- payout accounts and withdrawals ---------------------------------------------------------------------------------
CREATE TABLE payout_account (
    id                        UUID         PRIMARY KEY,
    partner_id                UUID         NOT NULL,
    currency                  VARCHAR(3)   NOT NULL CHECK (currency IN ('USD', 'ETB')),
    kind                      VARCHAR(10)  NOT NULL CHECK (kind IN ('BANK', 'STRIPE')),
    bank_id                   UUID         REFERENCES bank (id),
    account_number            VARCHAR(64),
    account_holder            VARCHAR(140),
    stripe_account_id         VARCHAR(64),
    stripe_details_submitted  BOOLEAN      NOT NULL DEFAULT FALSE,
    stripe_payouts_enabled    BOOLEAN      NOT NULL DEFAULT FALSE,
    status                    VARCHAR(30)  NOT NULL,   -- PENDING_APPROVAL APPROVED REJECTED NEEDS_STRIPE_ONBOARDING DISABLED
    status_note               VARCHAR(500),
    usable_from               TIMESTAMPTZ,
    is_default                BOOLEAN      NOT NULL DEFAULT FALSE,
    created_by                UUID,
    decided_by                UUID,
    decided_at                TIMESTAMPTZ,
    created_at                TIMESTAMPTZ  NOT NULL,
    updated_at                TIMESTAMPTZ  NOT NULL,
    CHECK (kind <> 'BANK' OR (bank_id IS NOT NULL AND account_number IS NOT NULL AND account_holder IS NOT NULL)),
    CHECK (kind <> 'STRIPE' OR stripe_account_id IS NOT NULL)
);
CREATE INDEX idx_payout_account_partner ON payout_account (partner_id, currency);
CREATE UNIQUE INDEX uq_payout_account_default ON payout_account (partner_id, currency) WHERE is_default AND status <> 'DISABLED';
CREATE UNIQUE INDEX uq_payout_account_stripe ON payout_account (stripe_account_id) WHERE stripe_account_id IS NOT NULL;

CREATE TABLE withdrawal (
    id                  UUID         PRIMARY KEY,
    partner_id          UUID         NOT NULL,
    app_id              UUID         NOT NULL,
    currency            VARCHAR(3)   NOT NULL CHECK (currency IN ('USD', 'ETB')),
    amount              BIGINT       NOT NULL CHECK (amount > 0),
    payout_account_id   UUID         NOT NULL REFERENCES payout_account (id),
    payout_snapshot     JSONB        NOT NULL,                     -- the account as it was when requested (what staff pay to)
    status              VARCHAR(12)  NOT NULL,                     -- REQUESTED APPROVED PAID REJECTED FAILED CANCELLED
    note                VARCHAR(500),
    reject_reason       VARCHAR(500),
    reference           VARCHAR(200),                              -- bank reference or Stripe transfer id
    failure_reason      VARCHAR(300),
    requested_by        UUID         NOT NULL,
    requested_by_name   VARCHAR(140),
    requested_at        TIMESTAMPTZ  NOT NULL,
    decided_by          UUID,
    decided_at          TIMESTAMPTZ,
    decision_note       VARCHAR(500),
    paid_at             TIMESTAMPTZ,
    updated_at          TIMESTAMPTZ  NOT NULL
);
CREATE INDEX idx_withdrawal_partner ON withdrawal (partner_id, requested_at DESC);
CREATE INDEX idx_withdrawal_status ON withdrawal (status, requested_at DESC);
