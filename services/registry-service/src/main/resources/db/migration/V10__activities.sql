-- Activities (docs section 17): mini apps host their own cards and answers; Adera keeps only who may show what.
-- One row per app that staff ever configured (or killed). An app without a row has activities off.
CREATE TABLE app_activity_settings (
    app_id               UUID         PRIMARY KEY REFERENCES mini_app (id) ON DELETE CASCADE,
    enabled              BOOLEAN      NOT NULL DEFAULT FALSE,
    -- approved card types, e.g. ["yes_no","dropdown"]; the phone drops any other type
    allowed_types        JSONB        NOT NULL DEFAULT '[]'::jsonb,
    max_cards            INT          NOT NULL DEFAULT 3    CHECK (max_cards BETWEEN 1 AND 10),
    max_hours            INT          NOT NULL DEFAULT 24   CHECK (max_hours BETWEEN 1 AND 720),
    min_refresh_seconds  INT          NOT NULL DEFAULT 120  CHECK (min_refresh_seconds BETWEEN 30 AND 3600),
    max_card_bytes       INT          NOT NULL DEFAULT 4096 CHECK (max_card_bytes BETWEEN 512 AND 8192),
    -- the partner's two endpoints, called by the phone (never by Adera)
    feed_url             VARCHAR(500),
    answer_url           VARCHAR(500),
    -- the kill switch: no new tickets, phones drop the app's cards at their next refresh
    killed               BOOLEAN      NOT NULL DEFAULT FALSE,
    kill_reason          VARCHAR(300),
    killed_at            TIMESTAMPTZ,
    killed_by            UUID,
    updated_at           TIMESTAMPTZ  NOT NULL,
    updated_by           UUID
);

-- The global kill switch: exactly one row (id = 1). kill_all stops activities of every app at once.
CREATE TABLE activity_global (
    id          SMALLINT     PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    kill_all    BOOLEAN      NOT NULL DEFAULT FALSE,
    reason      VARCHAR(300),
    updated_at  TIMESTAMPTZ,
    updated_by  UUID
);
INSERT INTO activity_global (id, kill_all) VALUES (1, FALSE);
