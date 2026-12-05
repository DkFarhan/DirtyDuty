-- Household invite link: one reusable link per household, shared by every member, replacing
-- one-time invite codes in the UI (existing codes keep working until they expire).
--
-- The link token is never stored. It is derived on demand as an HMAC of a server secret, the
-- household id and invite_link_version, so any member can be shown the same link again. Only its
-- SHA-256 (invite_link_hash) is stored, for lookup when someone opens the link. The hash is NULL
-- until a member first asks for the link: this migration cannot compute an HMAC without the secret.
-- Resetting the link bumps invite_link_version and rewrites the hash, so the old link stops working.
-- V44 adds the removed-member column in its own transaction, so no transaction here holds ACCESS
-- EXCLUSIVE on two tables at once.
SET LOCAL lock_timeout = '5s';

ALTER TABLE households
    ADD COLUMN invite_link_version INTEGER NOT NULL DEFAULT 1,
    ADD COLUMN invite_link_hash VARCHAR(64),
    ADD CONSTRAINT ck_households_invite_link_version CHECK (invite_link_version >= 1),
    ADD CONSTRAINT uq_households_invite_link_hash UNIQUE (invite_link_hash);
