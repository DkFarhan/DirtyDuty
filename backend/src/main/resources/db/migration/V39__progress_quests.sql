-- Progress Quests v1: weekly personal quests. Each member gets 1–3 quests per Progress week, picked
-- from their own chores (QuestService). Finishing one pays its bonus once, as a QUEST_COMPLETED
-- ledger row; an unfinished quest expires at the weekly close with no penalty.
--
-- Everything stays behind households.progress_enabled in the API. Rows are kept while it is off.

-- The ALTERs below take ACCESS EXCLUSIVE on the ledger and the awards: fail fast (and retry the
-- deploy) rather than queue every Progress read behind a running weekly close.
SET LOCAL lock_timeout = '5s';

-- 1. One row per quest. Progress isn't stored: it is derived from the ledger, the week's chores and
--    thanks whenever it is read, so a quest can never drift from the data behind it.
CREATE TABLE quests (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    household_id UUID NOT NULL REFERENCES households(id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    -- The household-local Monday of the quest's Progress week.
    week_start DATE NOT NULL
        CONSTRAINT ck_quests_week_start_monday CHECK (EXTRACT(ISODOW FROM week_start) = 1),
    quest_type TEXT NOT NULL
        CONSTRAINT ck_quests_quest_type
            CHECK (quest_type IN ('ROOM_DUTY', 'AHEAD', 'LEND_A_HAND', 'STEADY', 'THANKS',
                                  'CLEAN_SWEEP')),
    -- Type-specific settings, e.g. {"speciality": "bathroom"} for ROOM_DUTY.
    params JSONB NOT NULL DEFAULT '{}'::jsonb,
    target INTEGER NOT NULL CONSTRAINT ck_quests_target CHECK (target > 0),
    reward INTEGER NOT NULL CONSTRAINT ck_quests_reward CHECK (reward > 0),
    -- The plain-English text as generated, so a later wording change never rewrites a past quest.
    title TEXT NOT NULL CONSTRAINT ck_quests_title CHECK (char_length(btrim(title)) BETWEEN 1 AND 80),
    rule TEXT NOT NULL CONSTRAINT ck_quests_rule CHECK (char_length(btrim(rule)) BETWEEN 1 AND 120),
    reason TEXT NOT NULL CONSTRAINT ck_quests_reason CHECK (char_length(btrim(reason)) BETWEEN 1 AND 160),
    status TEXT NOT NULL DEFAULT 'ACTIVE'
        CONSTRAINT ck_quests_status CHECK (status IN ('ACTIVE', 'DONE', 'EXPIRED')),
    completed_at TIMESTAMPTZ,
    -- When the quest-done toast was shown; NULL while it is still to show.
    seen_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    -- One quest of each type per member and week. Generation inserts with ON CONFLICT DO NOTHING,
    -- so the weekly close and a lazy first read can race safely.
    CONSTRAINT uq_quests_household_user_week_type UNIQUE (household_id, user_id, week_start, quest_type),
    CONSTRAINT ck_quests_completed_at CHECK ((status = 'DONE') = (completed_at IS NOT NULL))
);

COMMENT ON TABLE quests IS
    'Weekly personal quests. Progress is derived on read; DONE pays one QUEST_COMPLETED ledger row '
    '(source_type QUEST, source_id = quests.id). Done quests are never revoked.';

-- The Quests card, the moments and the Quest medal all read one user's quests by week.
CREATE INDEX ix_quests_user_week ON quests (user_id, week_start);
-- The weekly close expires a household's ACTIVE quests.
CREATE INDEX ix_quests_household_week ON quests (household_id, week_start);

-- 2. The ledger pays quests. Quest points count toward the total (levels) only; every weekly
--    ranking, "this week", record and MVP query filters QUEST_COMPLETED out.
--    The widened CHECKs go in NOT VALID, so the ACCESS EXCLUSIVE lock here never scans the table
--    (new rows are still checked); V40 validates them in its own transaction under SHARE UPDATE
--    EXCLUSIVE, with reads and writes going on.
ALTER TABLE progress_events DROP CONSTRAINT ck_progress_events_event_type;
ALTER TABLE progress_events DROP CONSTRAINT ck_progress_events_source_type;
ALTER TABLE progress_events
    ADD CONSTRAINT ck_progress_events_event_type
        CHECK (event_type IN ('CHORE_COMPLETED', 'CLEAN_WEEK', 'CLUTCH_SAVE', 'QUEST_COMPLETED'))
        NOT VALID,
    ADD CONSTRAINT ck_progress_events_source_type
        CHECK (source_type IN ('CHORE_COMPLETION', 'WEEKLY_RESULT', 'QUEST'))
        NOT VALID;

-- 3. Finished quests count toward the Quest medal.
ALTER TABLE badge_awards DROP CONSTRAINT ck_badge_awards_source_type;
ALTER TABLE badge_awards
    ADD CONSTRAINT ck_badge_awards_source_type
        CHECK (source_type IN ('PROGRESS_EVENT', 'WEEKLY_RESULT', 'MONTHLY_AWARD', 'THANKS',
                               'QUEST'))
        NOT VALID;
