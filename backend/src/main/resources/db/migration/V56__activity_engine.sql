-- Activity engine: activity_events becomes the household's record of who did what. The app now
-- writes it through one recorder; this migration adds past completions and the indexes it needs.
--
-- One transaction. Creating the indexes blocks writes to activity_events, and the backfill's foreign
-- keys hold KEY SHARE locks on the households and memberships it refers to, until it commits. So the
-- old backend must be stopped first, as the deploy does; a completion it saved after the backfill
-- read them would also have no event. The lock timeout makes a busy table fail the migration quickly
-- (the deploy can be retried) rather than queue every request behind it.
SET LOCAL lock_timeout = '5s';

-- 1. Backfill: completions of the last 12 months (the retention), as the app records new ones.
--    Undo deletes the completion row, so an undone completion is never here. Nothing else is
--    backfilled: moves, skips, reassignments and edits kept no history of their own.
--
--    event_key is the completion's id, the same key the app uses for a new completion, so running
--    this again, or over completions the app already recorded, adds nothing.
--
--    onTime follows CreditRules.onTime for the person who marked it: late only for someone on the
--    turn, after its deadline. People are user ids only; the title is the occurrence's own copy.
--    Keys with no value are left out.
INSERT INTO activity_events
    (household_id, actor_user_id, event_type, entity_type, entity_id, event_key, metadata,
     occurred_at)
SELECT c.household_id,
       c.completed_by_user_id,
       'CHORE_COMPLETED',
       'CHORE',
       a.chore_id,
       'CHORE_COMPLETED:' || c.id,
       jsonb_strip_nulls(jsonb_build_object(
           'v', 1,
           'title', a.title_snapshot,
           'occurrenceId', a.id,
           'day', a.scheduled_for,
           'dueAt', to_char(a.due_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"'),
           'assignees', to_jsonb(turn.people),
           'creditedTo', to_jsonb(ARRAY(
               SELECT cr.user_id FROM completion_credits cr
               WHERE cr.completion_id = c.id ORDER BY cr.user_id)),
           'coveredFor', a.away_from_user_id,
           'onTime', NOT (c.completed_by_user_id = ANY (turn.people))
                     OR a.due_at IS NULL OR c.completed_at <= a.due_at,
           'backfilled', TRUE)),
       c.completed_at
FROM chore_completions c
JOIN chore_assignments a ON a.id = c.assignment_id AND a.household_id = c.household_id
CROSS JOIN LATERAL (
    SELECT ARRAY(
        SELECT aa.user_id FROM chore_assignment_assignees aa
        WHERE aa.assignment_id = a.id ORDER BY aa.user_id) AS people
) turn
WHERE c.completed_at >= NOW() - INTERVAL '12 months'
ON CONFLICT (event_key) DO NOTHING;

-- 2. Nightly retention deletes by age across all households; every other index leads with
--    something else.
CREATE INDEX ix_activity_time ON activity_events (occurred_at);

-- 3. One chore's timeline, newest first (every chore event has entity_type 'CHORE' and the
--    chore's id). It starts with the same columns as ix_activity_entity, which it replaces.
CREATE INDEX ix_activity_entity_time
    ON activity_events (entity_type, entity_id, occurred_at DESC);
DROP INDEX ix_activity_entity;

-- 4. No code reads this index, and it adds work to every event written.
DROP INDEX ix_activity_metadata_gin;

COMMENT ON TABLE activity_events IS
    'Who did what in each household, kept 12 months. Written only by ActivityRecorder, in the '
    'action''s own transaction. A null actor is an automatic change (DirtyDuty).';
COMMENT ON COLUMN activity_events.metadata IS
    'Typed, versioned facts ("v"; rows without it predate the recorder). Titles are copies; people '
    'are user ids only. Never names, emails, post bodies, notes, invite tokens or IP addresses.';
COMMENT ON COLUMN activity_events.correlation_id IS
    'Shared by all events of one action (a bulk change and what it caused). Null on rows from before '
    'the recorder and on backfilled ones.';
