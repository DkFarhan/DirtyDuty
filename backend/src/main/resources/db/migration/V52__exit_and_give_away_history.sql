-- A2.2: two kinds of history that must outlive the rows they were read from.
--
-- F67: "You were removed from <household>" was read from the user's latest membership row. A newer
-- membership is deleted with its household, which can leave an old REMOVED row looking latest and
-- bring the screen back. The user's last exit is now kept on users.
--
-- Clean Sweep: a chore someone gave away was read from accepted chore_requests. A request is
-- deleted with either of its occurrences, so deleting one side of a swap erased the give-away on
-- the other side. Give-aways are now kept per occurrence.
--
-- Both fixes share this one transaction, which holds ACCESS EXCLUSIVE on users and SHARE ROW
-- EXCLUSIVE on chore_assignments and household_memberships until it commits. The lock timeout makes
-- a busy table fail the migration quickly (the deploy can be retried) rather than queue every
-- request behind it. Both backfills are small.
SET LOCAL lock_timeout = '5s';

-- 1. The user's last exit from a household. Written with every leave, removal and household
--    deletion (LEFT for every member then: nobody removed them), and cleared when they join or
--    create one. The household's name is a copy, since the household may be deleted later.
--    Account deletion clears it: a deleted account never sees it, and the name is not kept for it.
ALTER TABLE users
    ADD COLUMN last_exit_kind VARCHAR(10),
    ADD COLUMN last_exit_at TIMESTAMPTZ,
    ADD COLUMN last_exit_household_name VARCHAR(120),
    ADD CONSTRAINT ck_users_last_exit_kind
        CHECK (last_exit_kind IN ('LEFT', 'REMOVED')),
    ADD CONSTRAINT ck_users_last_exit_complete
        CHECK ((last_exit_kind IS NULL) = (last_exit_at IS NULL)
               AND (last_exit_kind IS NULL) = (last_exit_household_name IS NULL));

-- Backfill from each user's latest membership that is not ACTIVE, ordered as the old read ordered
-- them. Users in a household still read nothing (they have an ACTIVE membership), as before; anyone
-- else sees what they see today: a latest legacy INVITED row still hides an older exit (nothing).
-- Deleted accounts keep nothing. Someone the old bug already hit (their newer membership went with
-- its household) can't be told apart in the data: they keep the removal until they join or create
-- a household, as today.
UPDATE users u
SET last_exit_kind = latest.status,
    last_exit_at = latest.exited_at,
    last_exit_household_name = latest.name
FROM (
    SELECT DISTINCT ON (m.user_id)
           m.user_id, m.status, COALESCE(m.left_at, m.joined_at, m.created_at) AS exited_at, h.name
    FROM household_memberships m
    JOIN households h ON h.id = m.household_id
    WHERE m.status IN ('LEFT', 'REMOVED', 'INVITED')
    ORDER BY m.user_id, COALESCE(m.left_at, m.joined_at, m.created_at) DESC, m.id
) latest
WHERE u.id = latest.user_id AND latest.status <> 'INVITED' AND u.account_status <> 'DELETED';

-- 2. Turns given away: one row per occurrence and person who passed it on themselves (the
--    requester's chore of an accepted hand-off or swap, and the side the accepter gave in a
--    swap). Owned by its own occurrence only (CASCADE), with no link to chore_requests, so
--    deleting the other occurrence of a swap, or the request, leaves it. The person goes to
--    household_memberships like completion_credits: memberships are kept when people leave, and
--    household deletion removes occurrences (and so these rows) before memberships.
CREATE TABLE occurrence_give_aways (
    occurrence_id UUID NOT NULL,
    household_id UUID NOT NULL,
    user_id UUID NOT NULL,
    -- The first time they gave it away; giving it away again keeps this one.
    given_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT pk_occurrence_give_aways PRIMARY KEY (occurrence_id, user_id),
    CONSTRAINT fk_occurrence_give_away_occurrence
        FOREIGN KEY (occurrence_id, household_id)
        REFERENCES chore_assignments(id, household_id) ON DELETE CASCADE,
    CONSTRAINT fk_occurrence_give_away_member
        FOREIGN KEY (household_id, user_id)
        REFERENCES household_memberships(household_id, user_id) ON DELETE NO ACTION
);

-- The Clean Sweep read filters by household and person (then occurrence, which the primary key
-- leads with); this also serves the membership foreign key.
CREATE INDEX ix_occurrence_give_aways_household_user
    ON occurrence_give_aways (household_id, user_id);

-- Backfill from accepted requests, as the old read derived them: the requester gave the request's
-- occurrence; in a swap the accepter gave the swap occurrence. Earliest time per pair. Only pairs
-- whose membership exists, so the backfill can't fail on an odd old row.
INSERT INTO occurrence_give_aways (occurrence_id, household_id, user_id, given_at)
SELECT given.occurrence_id, given.household_id, given.user_id, MIN(given.given_at)
FROM (
    SELECT r.occurrence_id, r.household_id, r.requester_user_id AS user_id,
           r.resolved_at AS given_at
    FROM chore_requests r
    WHERE r.status = 'ACCEPTED'
    UNION ALL
    SELECT r.swap_occurrence_id, r.household_id, r.resolved_by_user_id, r.resolved_at
    FROM chore_requests r
    WHERE r.status = 'ACCEPTED' AND r.type = 'SWAP' AND r.resolved_by_user_id IS NOT NULL
) given
JOIN household_memberships m ON m.household_id = given.household_id AND m.user_id = given.user_id
GROUP BY given.occurrence_id, given.household_id, given.user_id;

COMMENT ON TABLE occurrence_give_aways IS
    'Who passed an occurrence on themselves (accepted hand-off or swap), kept when the request or '
    'the other side of a swap is deleted. Admin reassigning and away cover are not give-aways.';
COMMENT ON COLUMN users.last_exit_household_name IS
    'Copy of the household''s name at the user''s last exit; the household may since be deleted.';
