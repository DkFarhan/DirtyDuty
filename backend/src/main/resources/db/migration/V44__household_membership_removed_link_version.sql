-- Household invite link (see V43): a removed member may not rejoin with the link that was current
-- when they were removed; once the link is reset (the version moves on) the new link works for them.
-- Set only for REMOVED rows. Its own migration so it takes ACCESS EXCLUSIVE on
-- household_memberships alone, never while also holding households.
SET LOCAL lock_timeout = '5s';

ALTER TABLE household_memberships
    ADD COLUMN removed_at_link_version INTEGER;

-- People removed before links existed are blocked from the first link until a reset, the same as
-- anyone removed later. Every household starts at version 1.
UPDATE household_memberships
SET removed_at_link_version = 1
WHERE status = 'REMOVED';
