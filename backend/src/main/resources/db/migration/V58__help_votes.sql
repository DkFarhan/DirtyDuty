-- Help center: "Was this helpful?" as totals per day and answer. No account, address, identifier or
-- text is stored, so nothing here points to a person. The answer's name comes from the page, which
-- anyone can call: its form is checked here and HelpVotes caps how many rows a day can get.
SET LOCAL lock_timeout = '5s';

CREATE TABLE help_votes (
  day DATE NOT NULL,
  answer VARCHAR(60) NOT NULL,
  vote VARCHAR(10) NOT NULL,
  count INTEGER NOT NULL DEFAULT 0,
  CONSTRAINT pk_help_votes PRIMARY KEY (day, answer, vote),
  CONSTRAINT ck_help_votes_answer CHECK (answer ~ '^[a-z0-9-]{1,60}$'),
  CONSTRAINT ck_help_votes_vote CHECK (vote IN ('YES', 'NO', 'UNCLEAR', 'WRONG', 'NOT_IT')),
  CONSTRAINT ck_help_votes_count CHECK (count >= 0)
);
