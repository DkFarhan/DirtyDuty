-- C-b "Who did it?": an assignee of a shared turn can credit the others who did it with them
-- (completion_credits, V48). Each person credited by someone else is told: CHORE_DONE_WITH_YOU.
--
-- The code sends its own title and message ("Farhan marked Dishes done with you" / "You both got
-- the points"); the template resolver still needs an enabled row per type, so this is a fallback.
-- notifications.type has no CHECK constraint, so nothing else changes.
INSERT INTO notification_templates (event_type, style, title_template, message_template)
VALUES ('CHORE_DONE_WITH_YOU', 'SYSTEM', 'Done with you',
        '{user_name} marked {chore_name} done with you.');
