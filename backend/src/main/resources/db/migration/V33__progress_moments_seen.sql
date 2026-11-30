-- Progress phase 4: moments (level-up, rank-up, streak orb unlock) derived from "seen" state.
--
-- There is no event table. GET /progress/moments compares what the member has now (the level from
-- the ledger, the closed weeks in weekly_results) with what they have already seen, and an ack
-- moves the seen mark forward. Both marks only ever increase, so racing requests are safe.

-- 1. The highest level the user has seen celebrated. The level belongs to the user (it sums points
--    over every household), so this does too, and it goes with the user row.
CREATE TABLE progress_seen (
    user_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    seen_level INTEGER NOT NULL
        CONSTRAINT ck_progress_seen_level CHECK (seen_level BETWEEN 1 AND 50),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE progress_seen IS
    'Per user: the highest level whose level-up or rank-up moment has been seen. Set to the current '
    'level on the first moments request, so nobody is shown a backlog at launch.';

-- 2. The latest closed week whose orb unlock the member has seen. Streak orbs belong to the
--    membership, so this sits with the streak. The weekly close's upsert doesn't touch it.
ALTER TABLE member_progress ADD COLUMN seen_orb_week DATE;

COMMENT ON COLUMN member_progress.seen_orb_week IS
    'The latest closed week (its Monday) whose streak orb unlock the member has seen; NULL until '
    'the first moments request sets the baseline.';
