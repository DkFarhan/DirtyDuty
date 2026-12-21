-- F53: an overdue reminder for a "When needed" job whose deadline is the moment someone pressed
-- "Needs doing" reads as still needing doing ("Bins still needs doing" / "Sam asked for this to be
-- done."), not as late. The notification stays a CHORE_OVERDUE (same timing, recipients,
-- preferences and quiet hours); NotificationScheduler only asks the template resolver for these
-- rows by name (template_event_type), and it falls back to the CHORE_OVERDUE rows if none match.
--
-- {flagged_by} is who pressed it, as the recipient reads it: their first name, "You", or "Someone"
-- once they have left. One variant set per personality style, like V9's CHORE_OVERDUE pack, and a
-- SYSTEM row so any other style still gets this wording. Insert-only.
INSERT INTO notification_templates (event_type, style, title_template, message_template)
VALUES
    ('CHORE_OVERDUE_NEEDS_DOING', 'SYSTEM', '{chore_name} still needs doing',
     '{flagged_by} asked for this to be done.'),

    ('CHORE_OVERDUE_NEEDS_DOING', 'NORMAL', '{chore_name} still needs doing',
     '{flagged_by} asked for this to be done.'),
    ('CHORE_OVERDUE_NEEDS_DOING', 'NORMAL', '{chore_name} still needs doing',
     '{flagged_by} asked for {chore_name} to be done.'),
    ('CHORE_OVERDUE_NEEDS_DOING', 'NORMAL', '{chore_name} still needs doing',
     'Reminder: {flagged_by} asked for this to be done.'),

    ('CHORE_OVERDUE_NEEDS_DOING', 'FUNNY', '{chore_name} still needs doing',
     '{flagged_by} asked for this to be done. {chore_name} has not, sadly, done itself.'),
    ('CHORE_OVERDUE_NEEDS_DOING', 'FUNNY', '{chore_name} still needs doing',
     '{flagged_by} asked for this to be done. {chore_name} is still waiting by the door.'),
    ('CHORE_OVERDUE_NEEDS_DOING', 'FUNNY', '{chore_name} still needs doing',
     '{flagged_by} asked for this to be done. {chore_name} is starting to feel ignored.'),

    ('CHORE_OVERDUE_NEEDS_DOING', 'MOTIVATIONAL', '{chore_name} still needs doing',
     '{flagged_by} asked for this to be done. A few minutes now and it is off everyone''s mind.'),
    ('CHORE_OVERDUE_NEEDS_DOING', 'MOTIVATIONAL', '{chore_name} still needs doing',
     '{flagged_by} asked for this to be done. One small push and {chore_name} is handled.'),

    ('CHORE_OVERDUE_NEEDS_DOING', 'COMPETITIVE', '{chore_name} still needs doing',
     '{flagged_by} asked for this to be done. Quick win: close out {chore_name}.'),
    ('CHORE_OVERDUE_NEEDS_DOING', 'COMPETITIVE', '{chore_name} still needs doing',
     '{flagged_by} asked for this to be done. Get {chore_name} on the board.'),

    ('CHORE_OVERDUE_NEEDS_DOING', 'MINIMAL', '{chore_name} still needs doing',
     '{flagged_by} asked for this to be done.');
