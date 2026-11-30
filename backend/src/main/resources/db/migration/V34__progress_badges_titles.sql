-- Progress phase 5: medals (badge awards), the medal-unlock seen marks, and the worn title.
--
-- Medals and titles belong to the user, so awards hang off users and count over every household
-- the user is in. Award rows are derived from the ledger (progress_events) and the closed weeks
-- (weekly_results) by BadgeService, which can recompute them at any time: the unique key makes
-- awarding idempotent, and earned_at is the time of the event that crossed the tier's threshold,
-- so a recompute writes the same rows. Awards are never revoked.

-- 1. One row per medal tier a user has earned.
CREATE TABLE badge_awards (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    -- A fixed key from the catalog in code (BadgeCatalog), e.g. 'takeovers'.
    badge_key TEXT NOT NULL
        CONSTRAINT ck_badge_awards_badge_key CHECK (badge_key ~ '^[a-z][a-z_]{0,39}$'),
    tier INTEGER NOT NULL
        CONSTRAINT ck_badge_awards_tier CHECK (tier BETWEEN 1 AND 5),
    earned_at TIMESTAMPTZ NOT NULL,
    -- What earned it: the ledger row or the closed week result that crossed the threshold.
    -- Polymorphic, so no foreign key; household_id records where it happened and has no foreign
    -- key either, so an award outlives a deleted household like the level does.
    source_type VARCHAR(30) NOT NULL
        CONSTRAINT ck_badge_awards_source_type
            CHECK (source_type IN ('PROGRESS_EVENT', 'WEEKLY_RESULT')),
    source_id UUID NOT NULL,
    household_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_badge_awards_user_badge_tier UNIQUE (user_id, badge_key, tier)
);

COMMENT ON TABLE badge_awards IS
    'Medal tiers a user has earned, counted over all their households. Recomputable from the '
    'ledger and weekly_results; inserting is idempotent through the unique key.';

-- The reconciler's medal pass picks the users whose ledger or closed weeks changed recently.
CREATE INDEX ix_progress_events_created_at ON progress_events (created_at);
CREATE INDEX ix_weekly_results_created_at ON weekly_results (created_at);

-- 2. The highest tier of each medal whose unlock moment the user has seen. Like progress_seen it
--    only moves forward (GREATEST), and it goes with the user row.
CREATE TABLE progress_badge_seen (
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    badge_key TEXT NOT NULL
        CONSTRAINT ck_progress_badge_seen_badge_key CHECK (badge_key ~ '^[a-z][a-z_]{0,39}$'),
    seen_tier INTEGER NOT NULL
        CONSTRAINT ck_progress_badge_seen_tier CHECK (seen_tier BETWEEN 0 AND 5),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, badge_key)
);

COMMENT ON TABLE progress_badge_seen IS
    'Per user and medal: the highest tier whose unlock moment has been seen. Set to the earned '
    'tiers on the first moments request after this phase, so nobody gets a backlog at launch.';

-- When the medal baseline was taken. NULL until the first moments request after this phase; the
-- request that sets it copies the earned tiers into progress_badge_seen and shows no medal.
ALTER TABLE progress_seen ADD COLUMN badges_baselined_at TIMESTAMPTZ;

-- 3. The title the member wears in this household. NULL wears the suggested title. Validated in
--    code against the user's unlocked titles; a title that is no longer unlocked falls back to the
--    suggested one when read.
ALTER TABLE member_progress ADD COLUMN chosen_title TEXT
    CONSTRAINT ck_member_progress_chosen_title
        CHECK (chosen_title IS NULL OR char_length(chosen_title) BETWEEN 1 AND 60);

COMMENT ON COLUMN member_progress.chosen_title IS
    'Key of the title the member chose to wear (e.g. spec:dishes:2, award:mvp, rank:veteran); NULL '
    'means the suggested title.';
