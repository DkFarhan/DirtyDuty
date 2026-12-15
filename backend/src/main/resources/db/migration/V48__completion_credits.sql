-- C-a: one credit rule. A completion is credited to a set of people (completion_credits).
-- Today that set is just whoever completed it; C-b will let an assignee of a shared turn add
-- the other assignees. completed_by_user_id stays on chore_completions: it is who tapped
-- (Undo permission, "marked by"), not who is credited.

-- 1. Lets credits point at (completion, household) together, the way chore_completions points
--    at chore_assignments(id, household_id), so a credit can never name a different household
--    from its completion's.
ALTER TABLE chore_completions
    ADD CONSTRAINT uq_chore_completions_id_household UNIQUE (id, household_id);

-- 2. One row per credited person. Credits are owned by their completion: Undo and household
--    deletion delete the completion, and its credits go with it (CASCADE). The person goes to
--    household_memberships like fk_completion_actor; accounts are soft-deleted and memberships
--    kept, so NO ACTION never blocks a leaver, and household deletion removes completions (and
--    so credits) before memberships.
CREATE TABLE completion_credits (
    completion_id UUID NOT NULL,
    household_id UUID NOT NULL,
    user_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),

    CONSTRAINT pk_completion_credits PRIMARY KEY (completion_id, user_id),
    CONSTRAINT fk_completion_credit_completion
        FOREIGN KEY (completion_id, household_id)
        REFERENCES chore_completions(id, household_id) ON DELETE CASCADE,
    CONSTRAINT fk_completion_credit_member
        FOREIGN KEY (household_id, user_id)
        REFERENCES household_memberships(household_id, user_id) ON DELETE NO ACTION
);

-- Per-person reads (week/month readers, stats, streaks). Lookups by completion use the primary key.
CREATE INDEX ix_completion_credits_household_user
    ON completion_credits (household_id, user_id);

-- 3. Backfill: every existing completion is credited to the person who completed it, which is
--    what it means today. Past progress_events and closed weeks/months are not re-scored.
INSERT INTO completion_credits (completion_id, household_id, user_id, created_at)
SELECT id, household_id, completed_by_user_id, completed_at
FROM chore_completions;

-- 4. Thanking a completion thanks everyone credited with it (but the sender): one row per recipient,
--    so each receives it. Still one thanks per sender per source, which the app checks; the key
--    gains the recipient. The new constraint's index still serves the per-source lookups.
ALTER TABLE thanks DROP CONSTRAINT uq_thanks_source_sender;
ALTER TABLE thanks
    ADD CONSTRAINT uq_thanks_source_sender_recipient
        UNIQUE (source_type, source_id, sender_user_id, recipient_user_id);

COMMENT ON TABLE completion_credits IS
    'Who is credited with a completion (done, points, effort). completed_by_user_id on '
    'chore_completions is only who marked it.';
