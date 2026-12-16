-- A1.1: membership, scheduling and notification edge cases.
--
-- 1. The edit version moves from chore_schedules to chores: a chore created without a schedule
--    had no row to hold it, so two stale edits of it both succeeded.
-- 2. Reminders for a turn are looked up by reference (reference_type='CHORE_ASSIGNMENT' AND
--    reference_id=?), which nothing indexed; cancelling a leaver's turns scanned notifications.
-- 3. Coverage, moved-turn and needs-someone notices name chores but keep their HOUSEHOLD
--    reference (the scheduler finds the household from it); they now also store which chores,
--    at which version, so a push held for quiet hours is checked again before it is sent.
-- 4. Ownership notices store the member they are about, so "Ben is now the owner" stops naming
--    Ben once Ben leaves (they have no actor to match).

-- 1. Every chore gets an edit version. It starts at its schedule's version, so edit forms that
--    are already open stay valid. chore_schedules holds at most one row per chore in practice
--    (the code reads it as one); no unique constraint enforces it.
ALTER TABLE chores ADD COLUMN version BIGINT NOT NULL DEFAULT 0;

UPDATE chores c
SET version = s.version
FROM chore_schedules s
WHERE s.chore_id = c.id;

COMMENT ON COLUMN chore_schedules.version IS
    'Legacy (V50): the edit version now lives on chores.version. No longer read or written.';

-- 2. A plain index (not CONCURRENTLY): Flyway runs this in a transaction, and notifications is
--    small enough that a short write lock while it builds is fine.
CREATE INDEX ix_notifications_reference_type_reference_id
    ON notifications(reference_type, reference_id);

-- 3. [{"choreId": "<uuid>", "version": n}, ...]; NULL for every other event. A held push whose
--    chores were paused, deleted or edited since (version moved on) is dropped.
ALTER TABLE notification_events ADD COLUMN chore_refs JSONB;

-- 4. The member a notice is about when that isn't its actor ("Ben is now the owner" has no
--    actor), so their name can be replaced with "Former member" once they leave. Set null with
--    the account, like the history it labels.
ALTER TABLE notification_events
    ADD COLUMN subject_user_id UUID REFERENCES users(id) ON DELETE SET NULL;

CREATE INDEX ix_notification_events_subject_user_id
    ON notification_events(subject_user_id)
    WHERE subject_user_id IS NOT NULL;
