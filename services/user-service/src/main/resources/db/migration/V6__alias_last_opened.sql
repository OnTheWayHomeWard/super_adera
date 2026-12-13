-- When the user last opened the mini app (set by the launch endpoint, written at most once an hour per app). Activities use it: an app
-- the user has not opened for ACTIVITY_SOURCE_INACTIVE_DAYS (90) is no longer an activity source, and the most recently opened apps
-- come first when a user has more than ACTIVITY_MAX_SOURCES (20). Existing ids count as opened when they were created.
ALTER TABLE app_user_alias ADD COLUMN last_opened_at TIMESTAMPTZ;
UPDATE app_user_alias SET last_opened_at = created_at;
ALTER TABLE app_user_alias ALTER COLUMN last_opened_at SET DEFAULT now();
ALTER TABLE app_user_alias ALTER COLUMN last_opened_at SET NOT NULL;

-- The activity sources of one user: their apps, most recently opened first.
CREATE INDEX idx_alias_user_opened ON app_user_alias (user_id, last_opened_at DESC);
