-- Household invite link (see V43, V44) is now the only way to join a household. One-time invite
-- codes have had no way to be created since the link launched, and the code join endpoint is gone,
-- so their table goes too. Dropping it takes its unique constraint, foreign keys and
-- ix_invitations_household with it; nothing references this table.
-- Forward-only: a backend image from before this release still maps this table, so rolling the
-- backend back past this migration is not safe.
SET LOCAL lock_timeout = '5s';

DROP TABLE IF EXISTS household_invitations;
