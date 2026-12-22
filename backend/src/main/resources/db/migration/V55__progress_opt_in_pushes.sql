-- C4–C5: Progress's opt-in pushes: the Monday recap and Saturday's streak at risk.
--
-- One transaction. The lock timeout makes a busy notification_preferences fail the migration
-- quickly (the deploy can be retried) rather than queue every request behind it.

SET LOCAL lock_timeout = '5s';

-- 1. The two switches in notification settings. Per person, and off until switched on (every
--    other type is on by default), so COALESCE(..., FALSE) wherever they are read.
ALTER TABLE notification_preferences
    ADD COLUMN weekly_recap_push_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN streak_risk_push_enabled BOOLEAN NOT NULL DEFAULT FALSE;

-- 2. One row per household, person, week and kind, taken before the push is made: the primary
--    key is what keeps each push to once a week (a catch-up close or a second run finds it taken).
--    Its id is the notification's reference_id, so the send-time check (after quiet hours, on a
--    retry) can find the week again and drop a streak warning that no longer applies.
--    ProgressPushService trims rows older than 60 days, a bounded batch at a time.
CREATE TABLE progress_push_sends (
    household_id UUID NOT NULL REFERENCES households(id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    week_start DATE NOT NULL,
    kind VARCHAR(20) NOT NULL
        CONSTRAINT ck_progress_push_sends_kind CHECK (kind IN ('WEEKLY_RECAP', 'STREAK_RISK')),
    id UUID NOT NULL DEFAULT gen_random_uuid()
        CONSTRAINT uq_progress_push_sends_id UNIQUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (household_id, user_id, week_start, kind)
);

CREATE INDEX ix_progress_push_sends_user_id ON progress_push_sends (user_id);
CREATE INDEX ix_progress_push_sends_created_at ON progress_push_sends (created_at);

-- 3. The text is written from the week's real numbers when the push is made (and the streak
--    warning again when it goes); these are fallbacks, as for THANKS_RECEIVED.
INSERT INTO notification_templates (event_type, style, title_template, message_template)
VALUES ('PROGRESS_WEEKLY_RECAP', 'SYSTEM', 'Your week in {household_name}',
        'Your week''s recap is ready.'),
       ('PROGRESS_STREAK_RISK', 'SYSTEM', 'Your streak is at risk',
        'Finish this week''s chores to keep it.');
