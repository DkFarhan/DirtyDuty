-- C1: repeating Board posts, plus two folded leftovers (grouped notices get a real column; the dead
-- INVITE_ACCEPTED template goes).
--
-- One transaction. ALTERs take ACCESS EXCLUSIVE on board_posts and notifications until it commits.
-- The lock timeout makes a busy table fail the migration quickly (the deploy can be retried) rather
-- than queue every request behind it. The backfill touches only grouped "assigned" notices.
SET LOCAL lock_timeout = '5s';

-- 1. A repeating event. Only the next date exists as a board_posts row: the series says what the
--    later dates look like and when they fall. Dates are calendar dates in the household's time
--    zone (a zone change keeps them as dates). Account deletion clears the author (the series goes
--    on as "Former member"); household deletion removes it.
CREATE TABLE board_post_series (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    household_id UUID NOT NULL REFERENCES households(id) ON DELETE CASCADE,
    author_user_id UUID REFERENCES users(id) ON DELETE SET NULL,
    title VARCHAR(120) NOT NULL CHECK (char_length(btrim(title)) BETWEEN 1 AND 120),
    details TEXT CHECK (details IS NULL OR char_length(details) <= 2000),
    start_time TIME,
    end_time TIME,
    notify_mode VARCHAR(20) NOT NULL DEFAULT 'EVERYONE'
        CHECK (notify_mode IN ('EVERYONE', 'PICKED', 'NONE')),
    -- The chores' RecurrenceRule subset, normalized; never FREQ=ONCE (no series = doesn't repeat).
    -- COUNT counts dates from starts_on.
    recurrence_rule TEXT NOT NULL
        CHECK (recurrence_rule LIKE 'FREQ=%' AND recurrence_rule NOT LIKE 'FREQ=ONCE%'),
    starts_on DATE NOT NULL,
    -- "Ends on a date" (inclusive). The rule has no UNTIL, as for chore schedules.
    ends_on DATE,
    -- The date of the series' latest post. The next one comes after it, so a date deleted with
    -- "Just this one" never comes back.
    current_on DATE NOT NULL,
    -- "Delete this and all future" / "Stop repeating": no more dates after this.
    stopped_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_board_post_series_times
        CHECK (end_time IS NULL OR (start_time IS NOT NULL AND end_time > start_time)),
    CONSTRAINT ck_board_post_series_ends CHECK (ends_on IS NULL OR ends_on >= starts_on),
    CONSTRAINT ck_board_post_series_current CHECK (current_on >= starts_on)
);

-- The materializer (past job and on-read): a household's running series.
CREATE INDEX ix_board_post_series_household_running
    ON board_post_series (household_id)
    WHERE stopped_at IS NULL;

-- notify_mode = PICKED: who each later date reminds, as board_post_recipients does for one post.
CREATE TABLE board_post_series_recipients (
    series_id UUID NOT NULL REFERENCES board_post_series(id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    PRIMARY KEY (series_id, user_id)
);

CREATE INDEX ix_board_post_series_recipients_user ON board_post_series_recipients (user_id);

-- Each date is an ordinary EVENT post linked to its series. Past posts keep the link until the
-- 30-day purge. One post per series and date, so creating the next one is idempotent even when
-- two requests race. The unique index also serves the foreign key.
ALTER TABLE board_posts
    ADD COLUMN series_id UUID REFERENCES board_post_series(id) ON DELETE SET NULL,
    ADD CONSTRAINT ck_board_post_series_event
        CHECK (series_id IS NULL OR (type = 'EVENT' AND NOT pinned));

CREATE UNIQUE INDEX uq_board_posts_series_date
    ON board_posts (series_id, event_date)
    WHERE series_id IS NOT NULL;

-- 2. Grouped "assigned" notices: the leader an absorbed notice sits under, as a column. Until now
--    this was the text 'Grouped into <uuid>' in its IN_APP delivery's last_error.
ALTER TABLE notifications
    ADD COLUMN grouped_into_id UUID REFERENCES notifications(id) ON DELETE SET NULL;

CREATE INDEX ix_notifications_grouped_into
    ON notifications (grouped_into_id)
    WHERE grouped_into_id IS NOT NULL;

-- Only IN_APP rows that are exactly the prefix plus a UUID, cast only after that test. The push
-- channel's 'Grouped into the morning push.' is a different note and is left alone. A leader that
-- no longer exists links nothing.
UPDATE notifications n
SET grouped_into_id = g.leader_id
FROM (
    SELECT d.notification_id,
           CAST(substring(d.last_error FROM 14) AS UUID) AS leader_id
    FROM notification_deliveries d
    WHERE d.channel = 'IN_APP'
      AND d.last_error ~ '^Grouped into [0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}$'
    OFFSET 0 -- keeps the regex filter ahead of the cast
) g
WHERE n.id = g.notification_id
  AND EXISTS (SELECT 1 FROM notifications l WHERE l.id = g.leader_id);

UPDATE notification_deliveries
SET last_error = NULL
WHERE channel = 'IN_APP'
  AND last_error ~ '^Grouped into [0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}$';

-- 3. D4: INVITE_ACCEPTED is never sent (an invite link has no inviter). Nothing references
--    notification_templates rows (no foreign keys), and no code emits the type.
DELETE FROM notification_templates WHERE event_type = 'INVITE_ACCEPTED';

COMMENT ON TABLE board_post_series IS
    'A repeating Board event. Only its next date exists as a board_posts row (series_id).';
COMMENT ON COLUMN board_post_series.current_on IS
    'Date of the latest post made for the series; the next date is the first one after it.';
COMMENT ON COLUMN notifications.grouped_into_id IS
    'A cancelled CHORE_ASSIGNED notice absorbed into this leader''s grouped notice.';
