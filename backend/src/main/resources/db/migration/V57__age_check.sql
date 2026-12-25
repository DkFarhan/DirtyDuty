-- Age check (13+): whether someone passed or was refused, and when. The birth month and year
-- they answered with are never stored. Both NULL: not asked yet.
SET LOCAL lock_timeout = '5s';

ALTER TABLE users
    ADD COLUMN age_confirmed_at TIMESTAMPTZ,
    ADD COLUMN age_refused_at TIMESTAMPTZ,
    ADD CONSTRAINT ck_users_age_one_outcome
        CHECK (age_confirmed_at IS NULL OR age_refused_at IS NULL);
