-- Activities (docs section 17). Adera stores no activity and no answer; only what users report and how many cards phones dropped.

-- A user reports a card ("spam", "scam" ...). The card is kept as the phone showed it, so staff see exactly what was reported, even
-- after the partner changed or removed it. Deleted after 90 days by a daily job.
CREATE TABLE activity_report (
    id               UUID         PRIMARY KEY,
    app_id           UUID         NOT NULL,
    user_id          UUID         NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    card_id          VARCHAR(64)  NOT NULL,
    reason           VARCHAR(12)  NOT NULL CHECK (reason IN ('SPAM', 'MISLEADING', 'OFFENSIVE', 'SCAM', 'OTHER')),
    note             VARCHAR(500),
    card             JSONB        NOT NULL,
    status           VARCHAR(10)  NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'DISMISSED', 'ACTIONED')),
    resolution_note  VARCHAR(500),
    resolved_by      UUID,
    resolved_at      TIMESTAMPTZ,
    created_at       TIMESTAMPTZ  NOT NULL
);
-- staff queue (newest first, by status, optionally one app), the per-user daily limit, and the 90-day cleanup
CREATE INDEX idx_activity_report_queue ON activity_report (status, created_at DESC, id DESC);
CREATE INDEX idx_activity_report_app ON activity_report (app_id, created_at DESC, id DESC);
CREATE INDEX idx_activity_report_user ON activity_report (user_id, created_at);
CREATE INDEX idx_activity_report_created ON activity_report (created_at);

-- Cards the phones dropped (broke a rule, or the feed failed), counted per app, day (UTC) and reason. Counts only: no user, no card.
-- Kept 90 days.
CREATE TABLE activity_drop_daily (
    app_id  UUID         NOT NULL,
    day     DATE         NOT NULL,
    reason  VARCHAR(20)  NOT NULL CHECK (reason IN ('type_not_allowed', 'expiry_too_long', 'too_large', 'over_max_cards', 'invalid_card',
                                                    'feed_error', 'feed_timeout')),
    count   BIGINT       NOT NULL,
    PRIMARY KEY (app_id, day, reason)
);
CREATE INDEX idx_activity_drop_day ON activity_drop_daily (day);
