-- Progress launch: Progress is on for every household, new and existing.
--
-- No points backfill is needed: since V31 the ledger, week closes and month closes have run for
-- every household whatever this flag says, so switching it on shows the full history at once.

-- Fail fast (and retry the deploy) rather than queue every households query behind the ALTER's
-- ACCESS EXCLUSIVE lock while a week or month close still holds a household row.
SET LOCAL lock_timeout = '5s';

-- New households get Progress on.
ALTER TABLE households ALTER COLUMN progress_enabled SET DEFAULT TRUE;

-- Every existing household gets it on too. Nobody could set the flag before this release, so nobody
-- chose off; re-running this is a no-op.
UPDATE households SET progress_enabled = TRUE WHERE progress_enabled = FALSE;
