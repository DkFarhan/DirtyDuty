-- Validates the CHECK V41 added NOT VALID. A migration of its own, so it runs after V41 has
-- committed and released its ACCESS EXCLUSIVE lock: VALIDATE CONSTRAINT takes only SHARE UPDATE
-- EXCLUSIVE, so chores can be read and written while the rows are scanned.
SET LOCAL lock_timeout = '5s';

ALTER TABLE chore_assignments VALIDATE CONSTRAINT ck_assignment_flag;
