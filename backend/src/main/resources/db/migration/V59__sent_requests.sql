-- A key for each save, so nothing is saved twice. The app sends a random key with every new chore,
-- set of chores, Board post and household, and the same key again when no proper answer came. The
-- key is stored in the same transaction as what it saved, so a second request with it is answered
-- with that instead of saving it once more. Kept for two days (SentRequestRetention).
SET LOCAL lock_timeout = '5s';

CREATE TABLE sent_requests (
  user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  request_key uuid NOT NULL,
  kind text NOT NULL,
  household_id uuid REFERENCES households(id) ON DELETE CASCADE,
  result_ids uuid[] NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (user_id, request_key),
  CONSTRAINT ck_sent_requests_kind CHECK (kind IN ('CHORE', 'CHORES', 'BOARD_POST', 'HOUSEHOLD'))
);

-- For deleting a household, and for the nightly cleanup.
CREATE INDEX ix_sent_requests_household_id ON sent_requests (household_id);
CREATE INDEX ix_sent_requests_created_at ON sent_requests (created_at);

-- A new household's key must outlive the household: sent once more after it was deleted, it says so
-- instead of making the household again.
COMMENT ON COLUMN sent_requests.household_id IS
  'Where it was saved; NULL for a new household, whose id is in result_ids';
COMMENT ON COLUMN sent_requests.result_ids IS
  'What was saved, in the order it was sent. No foreign key: it may have been deleted since';
