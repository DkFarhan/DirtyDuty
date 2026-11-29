-- Progress phase 1: the points ledger behind levels and ranks.
--
-- households.progress_enabled only hides or shows the Progress UI. Points are recorded for every
-- household regardless, so turning the flag on later shows the full history.
ALTER TABLE households ADD COLUMN progress_enabled BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE progress_events (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    household_id UUID NOT NULL,
    user_id UUID NOT NULL,
    -- Later phases widen these two checks (awards, corrections).
    event_type VARCHAR(40) NOT NULL
        CONSTRAINT ck_progress_events_event_type CHECK (event_type IN ('CHORE_COMPLETED')),
    points INTEGER NOT NULL,
    source_type VARCHAR(30) NOT NULL
        CONSTRAINT ck_progress_events_source_type CHECK (source_type IN ('CHORE_COMPLETION')),
    -- Polymorphic by source_type, so no foreign key; for CHORE_COMPLETION it is chore_completions.id.
    source_id UUID NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    -- The household-local Monday of the scoring week (see ProgressScoringService.weekStartFor).
    week_start DATE NOT NULL,
    details JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),

    -- One row per source, event and person: scoring the same completion twice inserts once.
    CONSTRAINT uq_progress_events_source UNIQUE (source_type, source_id, event_type, user_id),
    -- Rows belong to the membership. Household deletion removes them explicitly; the cascade also
    -- covers any direct membership delete so this table can never block one.
    CONSTRAINT fk_progress_events_member
        FOREIGN KEY (household_id, user_id)
        REFERENCES household_memberships(household_id, user_id) ON DELETE CASCADE
);

CREATE INDEX ix_progress_events_household_week ON progress_events (household_id, week_start);
CREATE INDEX ix_progress_events_user_occurred ON progress_events (user_id, occurred_at DESC);

COMMENT ON TABLE progress_events IS
    'Progress points ledger. Rows are never updated; a future correction adds a cancelling row '
    'with negative points. Totals, levels and week numbers are computed from it on read.';
