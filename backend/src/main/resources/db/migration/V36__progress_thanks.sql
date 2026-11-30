-- Progress phase 7: Thanks. A member sends a sticker to whoever finished a chore or fixed a Board
-- problem; the recipient gets at most one grouped push a day; thanks count toward the Thanks
-- medals and Best Teammate.
--
-- Everything stays behind households.progress_enabled in the API. Rows are kept while it is off,
-- so turning Progress back on brings them back.

-- 1. One row per sticker sent. The source is polymorphic (a chore_completions row or a
--    board_posts row), so it has no foreign key; the triggers in step 2 remove rows whose source
--    goes away, in the same transaction.
CREATE TABLE thanks (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    household_id UUID NOT NULL REFERENCES households(id) ON DELETE CASCADE,
    sender_user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    recipient_user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    source_type VARCHAR(20) NOT NULL
        CONSTRAINT ck_thanks_source_type CHECK (source_type IN ('COMPLETION', 'BOARD_FIX')),
    -- The completion id (COMPLETION) or the board post id (BOARD_FIX).
    source_id UUID NOT NULL,
    -- A fixed key from the sticker catalog in code (StickerCatalog), e.g. 'chefs_kiss'.
    sticker_key TEXT NOT NULL
        CONSTRAINT ck_thanks_sticker_key CHECK (sticker_key ~ '^[a-z][a-z_]{0,39}$'),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    -- One thanks per person per chore (or fix). Its index also serves the per-source lookups.
    CONSTRAINT uq_thanks_source_sender UNIQUE (source_type, source_id, sender_user_id),
    CONSTRAINT ck_thanks_not_self CHECK (sender_user_id <> recipient_user_id)
);

COMMENT ON TABLE thanks IS
    'Stickers sent for a finished chore (COMPLETION) or a fixed Board problem (BOARD_FIX). Counted '
    'by the Thanks medals (per user, all households) and Best Teammate (per household month).';

-- "Received by this user since …": today's card, the daily push, the Thanks received medal.
CREATE INDEX ix_thanks_recipient_created ON thanks (recipient_user_id, created_at);
-- The Thanks given medal.
CREATE INDEX ix_thanks_sender_created ON thanks (sender_user_id, created_at);
-- Best Teammate: thanks received in one household month.
CREATE INDEX ix_thanks_household_created ON thanks (household_id, created_at);

-- 2. Thanks stop counting when their source goes. There is no completion undo endpoint today, so
--    these cover every path that removes or reopens a completion (and any added later) inside the
--    caller's own transaction: a deleted completion, an occurrence leaving COMPLETED, a deleted
--    Board post (the 30-day purge or a delete). A problem marked not fixed keeps its thanks.
CREATE FUNCTION thanks_drop_for_deleted_completion() RETURNS trigger AS $$
BEGIN
    DELETE FROM thanks WHERE source_type = 'COMPLETION' AND source_id = OLD.id;
    RETURN OLD;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_chore_completions_drop_thanks
    AFTER DELETE ON chore_completions
    FOR EACH ROW EXECUTE FUNCTION thanks_drop_for_deleted_completion();

CREATE FUNCTION thanks_drop_for_reopened_occurrence() RETURNS trigger AS $$
BEGIN
    DELETE FROM thanks t
    USING chore_completions c
    WHERE t.source_type = 'COMPLETION' AND t.source_id = c.id AND c.assignment_id = NEW.id;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_chore_assignments_drop_thanks
    AFTER UPDATE OF status ON chore_assignments
    FOR EACH ROW
    WHEN (OLD.status = 'COMPLETED' AND NEW.status IS DISTINCT FROM 'COMPLETED')
    EXECUTE FUNCTION thanks_drop_for_reopened_occurrence();

CREATE FUNCTION thanks_drop_for_deleted_board_post() RETURNS trigger AS $$
BEGIN
    DELETE FROM thanks WHERE source_type = 'BOARD_FIX' AND source_id = OLD.id;
    RETURN OLD;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_board_posts_drop_thanks
    AFTER DELETE ON board_posts
    FOR EACH ROW EXECUTE FUNCTION thanks_drop_for_deleted_board_post();

-- 3. The Thanks switch in notification settings (push and the in-app entry).
ALTER TABLE notification_preferences
    ADD COLUMN thanks_enabled BOOLEAN NOT NULL DEFAULT TRUE;

-- 4. The daily grouped push: one row per recipient and local day, taken by the first thanks of
--    that day. Its id is the notification's reference_id; when the push fires (about an hour
--    later) it counts the distinct senders so far that day. The primary key is what keeps it to
--    one push a day. Rows older than a few days are deleted by ThanksService's cleanup.
CREATE TABLE thanks_push_days (
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    local_date DATE NOT NULL,
    id UUID NOT NULL DEFAULT gen_random_uuid()
        CONSTRAINT uq_thanks_push_days_id UNIQUE,
    -- The household whose thanks started the day; its time zone defines the day.
    household_id UUID NOT NULL REFERENCES households(id) ON DELETE CASCADE,
    send_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, local_date)
);

CREATE INDEX ix_thanks_push_days_household ON thanks_push_days (household_id);
CREATE INDEX ix_thanks_push_days_created_at ON thanks_push_days (created_at);

-- The text is written when the push fires (one sender or "N people"); these are fallbacks.
INSERT INTO notification_templates (event_type, style, title_template, message_template)
VALUES ('THANKS_RECEIVED', 'SYSTEM', 'Thanks', 'Your housemates thanked you today');

-- 5. Thanks count as a medal source.
ALTER TABLE badge_awards DROP CONSTRAINT ck_badge_awards_source_type;
ALTER TABLE badge_awards
    ADD CONSTRAINT ck_badge_awards_source_type
        CHECK (source_type IN ('PROGRESS_EVENT', 'WEEKLY_RESULT', 'MONTHLY_AWARD', 'THANKS'));
