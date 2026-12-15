-- PR A1: leaver turns, membership notifications and edit conflicts.
--
-- 1. needs_someone: everyone who did a chore has left (leave, removal or account deletion). The
--    schedule is paused and its turns stay cancelled until an owner or admin chooses someone, which
--    clears the flag. Stored rather than inferred, so a chore paused on purpose with nobody in it
--    is never shown as "Needs someone".
-- 2. version: every saved change to a chore bumps it; an edit sent with an older version is
--    refused (409) instead of silently overwriting someone else's change. Background re-plans
--    don't depend on it, so they never cause a conflict.
-- 3. Templates for the new notification types. The code sends its own title and message (with
--    chore names and days); the resolver still needs a row per type, so these are fallbacks.

-- 1, 2. Existing schedules: nobody needs choosing yet, and every open form starts at version 0.
ALTER TABLE chore_schedules ADD COLUMN needs_someone BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE chore_schedules ADD COLUMN version BIGINT NOT NULL DEFAULT 0;

-- When someone leaves, their old notifications stop naming them: found by the event's household
-- and actor, under the household lock, so that lookup needs an index.
CREATE INDEX ix_notification_events_household_actor
    ON notification_events (household_id, actor_user_id);

-- 3.
INSERT INTO notification_templates (event_type, style, title_template, message_template)
VALUES ('HOUSEHOLD_MEMBER_LEFT', 'SYSTEM', 'Household update',
        '{member_name} is no longer in {household_name}.'),
       ('HOUSEHOLD_NEW_OWNER', 'SYSTEM', 'You''re the owner',
        'You''re now the owner of {household_name}.'),
       ('HOUSEHOLD_OWNER_CHANGED', 'SYSTEM', 'Household update',
        '{member_name} is now the owner of {household_name}.'),
       ('CHORE_NEEDS_SOMEONE', 'SYSTEM', 'Needs someone',
        'A chore needs someone now that a member has left.'),
       ('CHORE_TURN_MOVED', 'SYSTEM', 'Your turn moved', 'Your next turn moved.'),
       ('CHORE_COVERING', 'SYSTEM', 'You''re covering',
        'You''re covering a chore while someone is away.');
