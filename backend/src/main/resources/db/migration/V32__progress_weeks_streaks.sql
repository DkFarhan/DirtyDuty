-- Progress phase 2: weekly close, member streaks and shields, the house streak, Clutch Save.
--
-- A week runs Monday to Sunday in the household's time zone and closes at Monday 12:00 local the
-- following week. WeekCloseService closes each week once, in order, and stores the results here;
-- closed weeks are never recomputed. Every table hangs off its household or membership and is
-- removed with it (HouseholdService.deleteHousehold also deletes them explicitly).

-- 1. The ledger gains weekly bonuses and Clutch Save.
ALTER TABLE progress_events DROP CONSTRAINT ck_progress_events_event_type;
ALTER TABLE progress_events DROP CONSTRAINT ck_progress_events_source_type;
ALTER TABLE progress_events
    ADD CONSTRAINT ck_progress_events_event_type
        CHECK (event_type IN ('CHORE_COMPLETED', 'CLEAN_WEEK', 'CLUTCH_SAVE')),
    ADD CONSTRAINT ck_progress_events_source_type
        CHECK (source_type IN ('CHORE_COMPLETION', 'WEEKLY_RESULT'));

-- 2. One row per closed household week. Its primary key is what makes closing a week happen once.
CREATE TABLE household_weeks (
    household_id UUID NOT NULL REFERENCES households(id) ON DELETE CASCADE,
    week_start DATE NOT NULL,
    closes_at TIMESTAMPTZ NOT NULL,
    due_count INTEGER NOT NULL,
    done_count INTEGER NOT NULL,
    on_time_count INTEGER NOT NULL,
    -- NULL when the week was frozen (nothing was due).
    completion_rate NUMERIC(5, 4),
    perfect BOOLEAN NOT NULL,
    outcome VARCHAR(12) NOT NULL
        CONSTRAINT ck_household_weeks_outcome
            CHECK (outcome IN ('MET', 'SHIELD_USED', 'MISSED', 'FROZEN')),
    house_streak_after INTEGER NOT NULL,
    active_members INTEGER NOT NULL,
    closed_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (household_id, week_start),
    CONSTRAINT ck_household_weeks_monday CHECK (EXTRACT(ISODOW FROM week_start) = 1),
    CONSTRAINT ck_household_weeks_counts
        CHECK (on_time_count >= 0 AND on_time_count <= done_count AND done_count <= due_count),
    CONSTRAINT ck_household_weeks_non_negative
        CHECK (house_streak_after >= 0 AND active_members >= 0)
);

COMMENT ON TABLE household_weeks IS
    'One closed week per household: the house result and the counts behind it. Written once by '
    'the weekly close and never updated.';

-- 3. One row per member present in a closed week.
CREATE TABLE weekly_results (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    household_id UUID NOT NULL,
    user_id UUID NOT NULL,
    week_start DATE NOT NULL,
    counted INTEGER NOT NULL,
    done INTEGER NOT NULL,
    on_time INTEGER NOT NULL,
    unfinished INTEGER NOT NULL,
    outcome VARCHAR(12) NOT NULL
        CONSTRAINT ck_weekly_results_outcome
            CHECK (outcome IN ('CLEAN', 'SHIELD_USED', 'MISSED', 'FROZEN')),
    points INTEGER NOT NULL,
    rank INTEGER NOT NULL,
    -- Normalised for later comparisons across households; NULL when there is nothing to divide by.
    completion_rate NUMERIC(5, 4),
    on_time_rate NUMERIC(5, 4),
    points_per_due NUMERIC(8, 2),
    streak_after INTEGER NOT NULL,
    shields_after INTEGER NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_weekly_results_counts
        CHECK (on_time >= 0 AND on_time <= done AND done <= counted
               AND unfinished = counted - done),
    -- Points can't go negative yet; a future correction phase would relax this with the ledger.
    CONSTRAINT ck_weekly_results_non_negative
        CHECK (points >= 0 AND rank >= 1 AND streak_after >= 0 AND shields_after >= 0),
    CONSTRAINT uq_weekly_results_member_week UNIQUE (household_id, user_id, week_start),
    CONSTRAINT fk_weekly_results_member
        FOREIGN KEY (household_id, user_id)
        REFERENCES household_memberships(household_id, user_id) ON DELETE CASCADE,
    CONSTRAINT fk_weekly_results_week
        FOREIGN KEY (household_id, week_start)
        REFERENCES household_weeks(household_id, week_start) ON DELETE CASCADE
);

CREATE INDEX ix_weekly_results_household_week ON weekly_results (household_id, week_start);

COMMENT ON TABLE weekly_results IS
    'Each present member''s result for a closed week: outcome, points, rank and normalised rates. '
    'Written once by the weekly close; a CLEAN result has a CLEAN_WEEK ledger row pointing at it.';

-- 4. Running streak state per member, as of the household's last closed week.
CREATE TABLE member_progress (
    household_id UUID NOT NULL,
    user_id UUID NOT NULL,
    current_streak INTEGER NOT NULL DEFAULT 0,
    best_streak INTEGER NOT NULL DEFAULT 0,
    shields SMALLINT NOT NULL DEFAULT 0
        CONSTRAINT ck_member_progress_shields CHECK (shields BETWEEN 0 AND 2),
    -- Clean weeks towards the next shield (one is earned at 4, then this resets).
    shield_progress SMALLINT NOT NULL DEFAULT 0
        CONSTRAINT ck_member_progress_shield_progress CHECK (shield_progress BETWEEN 0 AND 3),
    -- The last week a streak was broken, for the later Comeback goal.
    broken_week DATE,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_member_progress_streaks
        CHECK (current_streak >= 0 AND best_streak >= current_streak),
    PRIMARY KEY (household_id, user_id),
    CONSTRAINT fk_member_progress_member
        FOREIGN KEY (household_id, user_id)
        REFERENCES household_memberships(household_id, user_id) ON DELETE CASCADE
);

COMMENT ON TABLE member_progress IS
    'A member''s streak, best streak and shields in one household, updated by each weekly close.';

-- 5. Running house state, and how far the weekly close has got.
CREATE TABLE household_progress (
    household_id UUID PRIMARY KEY REFERENCES households(id) ON DELETE CASCADE,
    house_streak INTEGER NOT NULL DEFAULT 0,
    best_house_streak INTEGER NOT NULL DEFAULT 0,
    house_shields SMALLINT NOT NULL DEFAULT 0
        CONSTRAINT ck_household_progress_shields CHECK (house_shields BETWEEN 0 AND 1),
    -- Perfect weeks towards the next house shield (earned at 3, then this resets).
    perfect_weeks SMALLINT NOT NULL DEFAULT 0
        CONSTRAINT ck_household_progress_perfect_weeks CHECK (perfect_weeks BETWEEN 0 AND 2),
    -- NULL until the first week is closed; the close continues from the week after it.
    last_closed_week DATE,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT ck_household_progress_streaks
        CHECK (house_streak >= 0 AND best_house_streak >= house_streak)
);

COMMENT ON TABLE household_progress IS
    'The house streak and house shield, and the last week the weekly close has closed.';

-- 6. Every Clutch Save evaluation, awarded or not, so each candidate is evaluated once: without it a
--    late takeover that didn't qualify would be selected and re-checked on every run. Goes with its
--    completion (household deletion deletes completions; a membership with completions can't be
--    deleted on its own).
CREATE TABLE progress_clutch_evaluations (
    completion_id UUID PRIMARY KEY REFERENCES chore_completions(id) ON DELETE CASCADE,
    awarded BOOLEAN NOT NULL,
    evaluated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE progress_clutch_evaluations IS
    'One row per Clutch Save candidate evaluated (late, by someone not on the chore), with whether '
    'it was awarded. Candidate queries skip completions that have a row.';
