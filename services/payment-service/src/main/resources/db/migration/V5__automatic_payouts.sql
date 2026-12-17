-- Automatic settlement (decided 2026-12-17): when a payment succeeds, Adera keeps its fee and pays the net out at once to the
-- partner's approved default payout account for that currency. USD: a Stripe transfer to the partner's connected account
-- (source_transaction = the payment's charge). ETB: a payout through the local payout provider (for now a placeholder: staff pay by
-- hand and mark it paid). A partner without an approved account keeps the money in the app's balance; it is swept out once an
-- account is approved. Manual withdrawals (and the holding period, holdDays) stay as the fallback.

-- staff switch it per currency (Payment settings, audited)
ALTER TABLE payment_settings ADD COLUMN auto_payout JSONB NOT NULL DEFAULT '{"USD": true, "ETB": true}'::jsonb;

-- the charge behind the payment (the transfer's source_transaction), and whether its net was paid out automatically:
-- payout_status NULL = not yet (the sweep looks at these), AUTO = payout_id is the automatic payout carrying it,
-- NONE = nothing was left to pay out (the partner had withdrawn the money by hand)
ALTER TABLE payment ADD COLUMN provider_charge_id VARCHAR(100);
ALTER TABLE payment ADD COLUMN payout_status VARCHAR(10) CHECK (payout_status IN ('AUTO', 'NONE'));
ALTER TABLE payment ADD COLUMN payout_id UUID;
CREATE INDEX idx_payment_payout_due ON payment (currency, app_id, paid_at) WHERE status = 'SUCCEEDED' AND payout_status IS NULL;

-- payouts: MANUAL (a partner's withdrawal request, staff decide) or AUTO (one per payment, made by payment-service).
-- AUTO statuses: PENDING (being sent; retried while the provider is unreachable) -> PAID | FAILED (refused: the money is back in
-- available, retried with backoff, staff see the provider's message) ; PENDING_MANUAL (the local provider placeholder: staff pay by
-- hand, then mark it paid or reject it).
ALTER TABLE withdrawal ADD COLUMN kind VARCHAR(10) NOT NULL DEFAULT 'MANUAL' CHECK (kind IN ('MANUAL', 'AUTO'));
ALTER TABLE withdrawal ADD COLUMN payment_id UUID REFERENCES payment (id);
ALTER TABLE withdrawal ADD COLUMN provider VARCHAR(20);
ALTER TABLE withdrawal ADD COLUMN attempts INT NOT NULL DEFAULT 0;
ALTER TABLE withdrawal ADD COLUMN refusals INT NOT NULL DEFAULT 0;
ALTER TABLE withdrawal ADD COLUMN next_attempt_at TIMESTAMPTZ;
ALTER TABLE withdrawal ADD COLUMN locked_until TIMESTAMPTZ;
ALTER TABLE withdrawal ALTER COLUMN requested_by DROP NOT NULL;
ALTER TABLE withdrawal ALTER COLUMN status TYPE VARCHAR(16);
-- one live automatic payout per payment (a CANCELLED one, whose payout account was disabled, lets the sweep make a new one)
CREATE UNIQUE INDEX uq_withdrawal_auto_payment ON withdrawal (payment_id) WHERE kind = 'AUTO' AND status <> 'CANCELLED';
CREATE INDEX idx_withdrawal_auto_due ON withdrawal (next_attempt_at) WHERE kind = 'AUTO' AND status IN ('PENDING', 'FAILED');
CREATE INDEX idx_withdrawal_app ON withdrawal (app_id, requested_at DESC);
