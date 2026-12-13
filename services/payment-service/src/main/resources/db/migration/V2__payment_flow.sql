-- The payment flow: callbacks to the mini app (an outbox, so an event is never lost when notification-service is briefly away)
-- and the Stripe webhook events already handled (Stripe may deliver one event more than once).

CREATE TABLE callback_outbox (
    id               UUID         PRIMARY KEY,                     -- also the partner's Idempotency-Key for this event
    payment_id       UUID         NOT NULL REFERENCES payment (id),
    app_id           UUID         NOT NULL,
    event            VARCHAR(40)  NOT NULL,                        -- payment.succeeded | payment.failed
    data             JSONB        NOT NULL,
    status           VARCHAR(12)  NOT NULL,                        -- PENDING | SENT | SKIPPED | FAILED
    skip_reason      VARCHAR(60),
    attempts         INT          NOT NULL DEFAULT 0,
    next_attempt_at  TIMESTAMPTZ  NOT NULL,
    locked_until     TIMESTAMPTZ,
    last_error       VARCHAR(300),
    created_at       TIMESTAMPTZ  NOT NULL,
    updated_at       TIMESTAMPTZ  NOT NULL,
    UNIQUE (payment_id, event)
);
CREATE INDEX idx_outbox_due ON callback_outbox (next_attempt_at) WHERE status = 'PENDING';

CREATE TABLE stripe_event (
    id           VARCHAR(100) PRIMARY KEY,
    type         VARCHAR(80)  NOT NULL,
    object_id    VARCHAR(100),
    received_at  TIMESTAMPTZ  NOT NULL
);
