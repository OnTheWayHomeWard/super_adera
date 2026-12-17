-- One mini app's own fee, per currency and payment method, in basis points (450 = 4.5%). No row = the general fee from
-- payment_settings.fee_bps. The fee is still frozen onto each payment when it is created (payment.fee_bps), so changing
-- or clearing a row only affects payments created afterwards.
CREATE TABLE app_fee (
    app_id      UUID        NOT NULL,
    currency    VARCHAR(3)  NOT NULL CHECK (currency IN ('USD', 'ETB')),
    method      VARCHAR(10) NOT NULL,
    fee_bps     INT         NOT NULL CHECK (fee_bps BETWEEN 0 AND 5000),
    updated_at  TIMESTAMPTZ NOT NULL,
    updated_by  UUID,
    PRIMARY KEY (app_id, currency, method)
);
