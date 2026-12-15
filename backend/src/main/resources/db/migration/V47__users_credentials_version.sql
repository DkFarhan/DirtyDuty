-- Session revocation: a password change signs out every other session, even when deleting the
-- stored sessions fails.
--
-- credentials_version goes up by one in the same transaction that sets or clears a password for an
-- existing account (reset, change, email-verification recovery, account deletion; any future path
-- that clears a password must bump it too). Each session is stamped with the version it signed in
-- at; a request whose stamp no longer matches is answered as an expired session. Existing rows and
-- new sign-ups start at 0, and a session with no stamp counts as 0, so deploying this signs nobody
-- out until their next password change.
ALTER TABLE users
    ADD COLUMN credentials_version BIGINT NOT NULL DEFAULT 0;
