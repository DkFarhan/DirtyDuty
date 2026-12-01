-- Progress phase 8: stories. The one-time Welcome, the Monday recap and the streak-at-risk banner
-- are all derived from what a member has already seen, like the phase 4 moments. These marks only
-- ever move forward, so racing requests are safe.

-- 1. When the user finished (or skipped) the Welcome to Progress. One Welcome ever per user,
--    across every household, so it sits on the user's progress_seen row. NULL: not seen yet.
ALTER TABLE progress_seen ADD COLUMN welcome_seen_at TIMESTAMPTZ;

COMMENT ON COLUMN progress_seen.welcome_seen_at IS
    'When the user finished or skipped the one-time Welcome to Progress; NULL until then.';

-- 2. The latest closed week (its Monday) whose Monday recap the member has seen in this household.
--    Marking the Welcome seen also sets it to the latest closed week, so launch day never shows a
--    Welcome and a recap back to back. The weekly close's upsert doesn't touch it.
ALTER TABLE member_progress ADD COLUMN recap_seen_week DATE;

COMMENT ON COLUMN member_progress.recap_seen_week IS
    'The latest closed week (its Monday) whose Monday recap the member has seen; NULL before any.';

-- 3. The week (its Monday) whose streak-at-risk banner the member dismissed on Home. The banner
--    shows again the next week it applies.
ALTER TABLE member_progress ADD COLUMN risk_dismissed_week DATE;

COMMENT ON COLUMN member_progress.risk_dismissed_week IS
    'The current week (its Monday) when the member last dismissed the streak-at-risk banner.';

-- Monday is the only valid value for both, like the week columns elsewhere.
ALTER TABLE member_progress
    ADD CONSTRAINT ck_member_progress_recap_seen_week_monday
        CHECK (recap_seen_week IS NULL OR EXTRACT(ISODOW FROM recap_seen_week) = 1),
    ADD CONSTRAINT ck_member_progress_risk_dismissed_week_monday
        CHECK (risk_dismissed_week IS NULL OR EXTRACT(ISODOW FROM risk_dismissed_week) = 1);
