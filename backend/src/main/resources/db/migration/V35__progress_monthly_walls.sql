-- Progress phase 6: monthly walls. The monthly close, the Wall of Fame and Hall of Fame awards,
-- the Wall of Shame result and its household setting.
--
-- A month is a calendar month in the household's time zone and closes on the 1st of the next
-- month at 12:00 local. MonthCloseService closes each month once, in order, and stores the result
-- here; closed months are never recomputed. Everything hangs off the household and goes with it.

-- 1. The Wall of Shame setting: off by default; only owners and admins can change it.
ALTER TABLE households ADD COLUMN wall_of_shame_enabled BOOLEAN NOT NULL DEFAULT FALSE;
-- When the setting last changed (NULL: never). A month closing late counts the Wall of Shame only
-- if it was on and unchanged since the month's close, so a backfill never shames a month the
-- household didn't have it on for.
ALTER TABLE households ADD COLUMN wall_of_shame_changed_at TIMESTAMPTZ;

-- 2. One row per closed household month. Its primary key is what makes closing a month happen
--    once, and it tells "no awards: fewer than 2 members qualified" from "not closed yet".
CREATE TABLE household_months (
    household_id UUID NOT NULL REFERENCES households(id) ON DELETE CASCADE,
    -- The 1st of the month (household-local calendar month).
    month DATE NOT NULL,
    -- When the month was due to close (the 1st of the next month, 12:00 local), and when it did.
    closes_at TIMESTAMPTZ NOT NULL,
    closed_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    -- Members with at least 3 counted chores that month. Awards need 2 or more.
    members_qualified INTEGER NOT NULL,
    -- Whether the Wall of Shame was on when the month closed (read under the household row lock).
    shame_enabled_at_close BOOLEAN NOT NULL,
    PRIMARY KEY (household_id, month),
    CONSTRAINT ck_household_months_first_day CHECK (EXTRACT(DAY FROM month) = 1),
    CONSTRAINT ck_household_months_qualified CHECK (members_qualified >= 0)
);

COMMENT ON TABLE household_months IS
    'One closed month per household. Written once by the monthly close; never recomputed.';

-- 3. The month's awards: Wall of Fame (mvp, most_reliable, best_teammate) and the Wall of Shame.
--    One row per award at most; an award nobody won has no row. The stats are the ones it was won
--    on, frozen at the close.
CREATE TABLE monthly_awards (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    household_id UUID NOT NULL,
    month DATE NOT NULL,
    award_key TEXT NOT NULL
        CONSTRAINT ck_monthly_awards_award_key
            CHECK (award_key IN ('mvp', 'most_reliable', 'best_teammate', 'wall_of_shame')),
    -- NULL only for a clean-month Wall of Shame row (nobody qualified for it). An award goes with
    -- the winner's account, like their medals.
    user_id UUID REFERENCES users(id) ON DELETE CASCADE,
    points INTEGER NOT NULL DEFAULT 0,
    counted INTEGER NOT NULL DEFAULT 0,
    done INTEGER NOT NULL DEFAULT 0,
    on_time INTEGER NOT NULL DEFAULT 0,
    unfinished INTEGER NOT NULL DEFAULT 0,
    -- Takeovers plus Clutch Saves that month (Best Teammate). Thanks join this in phase 7.
    helps INTEGER NOT NULL DEFAULT 0,
    -- on_time / counted, 0–1; NULL for the clean-month row.
    on_time_rate NUMERIC(5, 4),
    -- A key from the joke title catalog in code (MonthRules.JOKE_TITLES); shame winners only.
    joke_title_key TEXT
        CONSTRAINT ck_monthly_awards_joke_title_key
            CHECK (joke_title_key IS NULL OR joke_title_key ~ '^[a-z][a-z_]{0,39}$'),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_monthly_awards_household_month_award UNIQUE (household_id, month, award_key),
    CONSTRAINT fk_monthly_awards_month
        FOREIGN KEY (household_id, month)
        REFERENCES household_months(household_id, month) ON DELETE CASCADE,
    CONSTRAINT ck_monthly_awards_winner
        CHECK (user_id IS NOT NULL OR award_key = 'wall_of_shame'),
    CONSTRAINT ck_monthly_awards_joke_title
        CHECK ((joke_title_key IS NOT NULL) = (award_key = 'wall_of_shame' AND user_id IS NOT NULL)),
    CONSTRAINT ck_monthly_awards_non_negative
        CHECK (counted >= 0 AND done >= 0 AND on_time >= 0 AND unfinished >= 0 AND helps >= 0)
);

COMMENT ON TABLE monthly_awards IS
    'Monthly wall winners per household (Wall of Fame and Wall of Shame). Written once by the '
    'monthly close. Fame wins count toward the MVP, Most Reliable and Best Teammate medals.';

-- Medal counts and the housemate card read a user's wins by award.
CREATE INDEX ix_monthly_awards_user_award ON monthly_awards (user_id, award_key);
-- The reconciler's medal pass picks users whose wins arrived recently.
CREATE INDEX ix_monthly_awards_created_at ON monthly_awards (created_at);

-- 4. Medals can now be earned by a monthly win.
ALTER TABLE badge_awards DROP CONSTRAINT ck_badge_awards_source_type;
ALTER TABLE badge_awards
    ADD CONSTRAINT ck_badge_awards_source_type
        CHECK (source_type IN ('PROGRESS_EVENT', 'WEEKLY_RESULT', 'MONTHLY_AWARD'));
