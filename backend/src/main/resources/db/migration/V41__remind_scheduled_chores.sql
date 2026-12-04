-- Home clarity: "Remind <name>" on a housemate's scheduled chore that is due today or overdue.
--
-- It is the same flag as "Needs doing" on a When needed chore (flagged_at, flagged_by_user_id):
-- one reminder every two hours per chore, the same push and in-app notification, and the same
-- "remind again at" time read from flagged_at. V22 allowed a flag on AS_NEEDED occurrences only;
-- the pairing rule stays, the kind rule goes.
--
-- The new CHECK is looser than the old one, so every row already satisfies it. It goes in NOT
-- VALID, so the ACCESS EXCLUSIVE lock here never scans chore_assignments; V42 validates it in its
-- own transaction under SHARE UPDATE EXCLUSIVE while reads and writes go on.
SET LOCAL lock_timeout = '5s';

ALTER TABLE chore_assignments DROP CONSTRAINT ck_assignment_flag;
ALTER TABLE chore_assignments
    ADD CONSTRAINT ck_assignment_flag
        CHECK ((flagged_at IS NULL) = (flagged_by_user_id IS NULL))
        NOT VALID;
