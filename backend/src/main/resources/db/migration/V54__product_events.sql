-- C2: first-party funnel analytics. Raw product events (kept 180 days) and daily totals (kept
-- forever), backfilled from the real tables so Insights has history on day one.
--
-- One transaction. The new foreign keys take SHARE ROW EXCLUSIVE on users and households until it
-- commits; the backfill only reads. The lock timeout makes a busy table fail the migration quickly
-- (the deploy can be retried) rather than queue every request behind it.
SET LOCAL lock_timeout = '5s';

-- 1. Raw events. No IP, user agent or free text: props holds only allowlisted keys and values.
--    Account deletion clears user_id and household_id (the row stays, so totals keep counting it);
--    household deletion clears household_id.
CREATE TABLE product_events (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name VARCHAR(32) NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    user_id UUID REFERENCES users(id) ON DELETE SET NULL,
    household_id UUID REFERENCES households(id) ON DELETE SET NULL,
    anon_id UUID,
    props JSONB NOT NULL DEFAULT '{}'::jsonb,
    CONSTRAINT ck_product_events_name CHECK (name IN (
        'visit', 'auth_start', 'link_user',
        'account_created', 'email_verified', 'first_household', 'first_chore_setup',
        'first_completion', 'has_housemate', 'returned_week', 'app_active')),
    CONSTRAINT ck_product_events_props CHECK (
        jsonb_typeof(props) = 'object'
        AND (props - ARRAY['method', 'path', 'device', 'standalone']) = '{}'::jsonb
        AND octet_length(props::text) <= 256
        AND (props->>'method' IS NULL OR props->>'method' IN ('EMAIL', 'GOOGLE'))
        AND (props->>'path' IS NULL OR props->>'path' IN ('CREATED', 'JOINED'))
        AND (props->>'device' IS NULL OR props->>'device' IN ('mobile', 'desktop'))
        AND (props->'standalone' IS NULL OR jsonb_typeof(props->'standalone') = 'boolean')),
    -- Beacon events are anonymous; link_user carries both ids (user_id until account deletion).
    CONSTRAINT ck_product_events_anon CHECK (
        name NOT IN ('visit', 'auth_start', 'link_user') OR anon_id IS NOT NULL),
    CONSTRAINT ck_product_events_anonymous_only CHECK (
        name NOT IN ('visit', 'auth_start') OR user_id IS NULL)
);

-- Insights: a step's events in a window; the daily series; rollup and purge by time.
CREATE INDEX ix_product_events_name_time ON product_events (name, occurred_at);
CREATE INDEX ix_product_events_time ON product_events (occurred_at);
-- A person's steps (funnel joins, account deletion); also serves the users foreign key.
CREATE INDEX ix_product_events_user_name
    ON product_events (user_id, name, occurred_at)
    WHERE user_id IS NOT NULL;
-- Before-sign-up steps and link lookups.
CREATE INDEX ix_product_events_anon
    ON product_events (anon_id, name)
    WHERE anon_id IS NOT NULL;
-- Serves the households foreign key (ON DELETE SET NULL).
CREATE INDEX ix_product_events_household
    ON product_events (household_id)
    WHERE household_id IS NOT NULL;

-- Once-per-person steps: retries and races insert with ON CONFLICT DO NOTHING.
CREATE UNIQUE INDEX uq_product_events_user_step
    ON product_events (user_id, name)
    WHERE name IN ('account_created', 'email_verified', 'first_household', 'first_chore_setup',
                   'first_completion', 'has_housemate', 'returned_week');
-- At most one app_active per person per UTC day.
CREATE UNIQUE INDEX uq_product_events_user_active_day
    ON product_events (user_id, ((occurred_at AT TIME ZONE 'UTC')::date))
    WHERE name = 'app_active';
-- An anonymous id links to one account, once.
CREATE UNIQUE INDEX uq_product_events_anon_link
    ON product_events (anon_id)
    WHERE name = 'link_user';

-- 2. Daily totals, rolled up nightly from raw events and kept forever. '' = no value for a
--    dimension, so the primary key needs no NULLs.
CREATE TABLE product_event_daily (
    day DATE NOT NULL,
    name VARCHAR(32) NOT NULL,
    method VARCHAR(16) NOT NULL DEFAULT '',
    path VARCHAR(16) NOT NULL DEFAULT '',
    device VARCHAR(16) NOT NULL DEFAULT '',
    count INTEGER NOT NULL CHECK (count >= 0),
    unique_users INTEGER NOT NULL CHECK (unique_users >= 0),
    unique_anons INTEGER NOT NULL CHECK (unique_anons >= 0),
    CONSTRAINT pk_product_event_daily PRIMARY KEY (day, name, method, path, device)
);

-- 3. Backfill. Deleted accounts are skipped. Membership periods: joined_at until left_at, or open
--    while ACTIVE (a LEFT/REMOVED row without left_at is treated as zero-length). Memberships of
--    deleted households went with them, so their history is lost.
CREATE TEMP TABLE v54_stints ON COMMIT DROP AS
SELECT m.user_id,
       m.household_id,
       m.joined_at,
       CASE WHEN m.status = 'ACTIVE' THEN 'infinity'::timestamptz
            ELSE COALESCE(m.left_at, m.joined_at) END AS ended_at,
       (h.created_by_user_id = m.user_id) AS created_household,
       (u.account_status <> 'DELETED') AS counted
FROM household_memberships m
JOIN households h ON h.id = m.household_id
JOIN users u ON u.id = m.user_id
WHERE m.status IN ('ACTIVE', 'LEFT', 'REMOVED') AND m.joined_at IS NOT NULL;

-- account_created: GOOGLE when the Google identity came with the account (same transaction),
-- not when it was linked later.
INSERT INTO product_events (name, occurred_at, user_id, props)
SELECT 'account_created', u.created_at, u.id,
       jsonb_build_object('method',
           CASE WHEN EXISTS (
               SELECT 1 FROM external_auth_identity e
               WHERE e.user_id = u.id AND e.provider = 'GOOGLE'
                 AND e.created_at <= u.created_at + INTERVAL '1 minute')
           THEN 'GOOGLE' ELSE 'EMAIL' END)
FROM users u
WHERE u.account_status <> 'DELETED';

-- email_verified: the stored verification time (Google accounts: set at creation).
INSERT INTO product_events (name, occurred_at, user_id)
SELECT 'email_verified', u.email_verified_at, u.id
FROM users u
WHERE u.account_status <> 'DELETED' AND u.email_verified_at IS NOT NULL;

-- first_household: earliest membership; CREATED if they created that household.
INSERT INTO product_events (name, occurred_at, user_id, household_id, props)
SELECT DISTINCT ON (s.user_id)
       'first_household', s.joined_at, s.user_id, s.household_id,
       jsonb_build_object('path', CASE WHEN s.created_household THEN 'CREATED' ELSE 'JOINED' END)
FROM v54_stints s
WHERE s.counted
ORDER BY s.user_id, s.joined_at, s.household_id;

-- first_chore_setup: the first time they were in a household that had a chore (its first chore
-- arriving while they were there, or joining a household that already had one).
INSERT INTO product_events (name, occurred_at, user_id, household_id)
SELECT DISTINCT ON (s.user_id)
       'first_chore_setup', GREATEST(s.joined_at, fc.first_at), s.user_id, s.household_id
FROM v54_stints s
JOIN (SELECT household_id, MIN(created_at) AS first_at FROM chores GROUP BY household_id) fc
  ON fc.household_id = s.household_id
WHERE s.counted AND GREATEST(s.joined_at, fc.first_at) < s.ended_at
ORDER BY s.user_id, GREATEST(s.joined_at, fc.first_at), s.household_id;

-- first_completion: their earliest completion.
INSERT INTO product_events (name, occurred_at, user_id, household_id)
SELECT DISTINCT ON (c.completed_by_user_id)
       'first_completion', c.completed_at, c.completed_by_user_id, c.household_id
FROM chore_completions c
JOIN users u ON u.id = c.completed_by_user_id
WHERE u.account_status <> 'DELETED'
ORDER BY c.completed_by_user_id, c.completed_at, c.id;

-- has_housemate: the first moment another member's period overlapped theirs in one household
-- (a deleted account still counts as the housemate).
INSERT INTO product_events (name, occurred_at, user_id, household_id)
SELECT DISTINCT ON (a.user_id)
       'has_housemate', GREATEST(a.joined_at, b.joined_at), a.user_id, a.household_id
FROM v54_stints a
JOIN v54_stints b ON b.household_id = a.household_id AND b.user_id <> a.user_id
WHERE a.counted
  AND GREATEST(a.joined_at, b.joined_at) < LEAST(a.ended_at, b.ended_at)
ORDER BY a.user_id, GREATEST(a.joined_at, b.joined_at), a.household_id;

-- returned_week: sessions keep only the latest access of live sessions, so the history signal is
-- the first completion on a local day >= 7 days after sign-up (household time zone, UTC if it is
-- not a known zone). Undercounts people who came back without completing anything.
INSERT INTO product_events (name, occurred_at, user_id, household_id)
SELECT DISTINCT ON (c.completed_by_user_id)
       'returned_week', c.completed_at, c.completed_by_user_id, c.household_id
FROM chore_completions c
JOIN users u ON u.id = c.completed_by_user_id
JOIN households h ON h.id = c.household_id
LEFT JOIN pg_timezone_names tz ON tz.name = h.timezone
WHERE u.account_status <> 'DELETED'
  AND (c.completed_at AT TIME ZONE COALESCE(tz.name, 'UTC'))::date
      - (u.created_at AT TIME ZONE COALESCE(tz.name, 'UTC'))::date >= 7
ORDER BY c.completed_by_user_id, c.completed_at, c.id;

-- Daily totals for the backfilled history, so it outlives the first 180-day purge.
INSERT INTO product_event_daily (day, name, method, path, device, count, unique_users, unique_anons)
SELECT (e.occurred_at AT TIME ZONE 'UTC')::date, e.name,
       COALESCE(e.props->>'method', ''), COALESCE(e.props->>'path', ''),
       COALESCE(e.props->>'device', ''),
       COUNT(*), COUNT(DISTINCT e.user_id), COUNT(DISTINCT e.anon_id)
FROM product_events e
GROUP BY 1, 2, 3, 4, 5;

COMMENT ON TABLE product_events IS
    'First-party product events for the owner-only Insights funnel. Raw rows are purged after 180 '
    'days; account deletion clears user_id and household_id.';
COMMENT ON COLUMN product_events.anon_id IS
    'Random id from the visitor''s browser storage (no cookie, no IP). Linked to an account only '
    'through one link_user row.';
COMMENT ON TABLE product_event_daily IS
    'Daily totals of product_events (UTC days), rolled up nightly and kept forever.';
