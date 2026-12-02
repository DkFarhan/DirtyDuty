-- Validates the CHECK constraints V39 added NOT VALID. A migration of its own, so it runs in its own
-- transaction after V39 has committed and released its ACCESS EXCLUSIVE locks: VALIDATE CONSTRAINT
-- takes only SHARE UPDATE EXCLUSIVE, so Progress reads and writes go on while the rows are scanned.
SET LOCAL lock_timeout = '5s';

ALTER TABLE progress_events VALIDATE CONSTRAINT ck_progress_events_event_type;
ALTER TABLE progress_events VALIDATE CONSTRAINT ck_progress_events_source_type;
ALTER TABLE badge_awards VALIDATE CONSTRAINT ck_badge_awards_source_type;
