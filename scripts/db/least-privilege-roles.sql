-- The two database roles of the app: dirtyduty_migrator owns the schema (Flyway uses it) and
-- dirtyduty_app reads and writes rows (the running app uses it). Run as the current superuser on
-- the app's database, with psql, as described in docs/security/db-least-privilege-runbook.md.
--
-- Reads DB_MIGRATOR_PASSWORD and DB_APP_PASSWORD from psql's environment. Safe to run again: it
-- sets the same state, and everything happens in one transaction or not at all.
\set ON_ERROR_STOP 1
\set QUIET 1
-- Keep the passwords below out of the server log, even if a statement fails.
SET log_statement = 'none';
SET log_min_duration_statement = -1;
SET log_min_duration_sample = -1;
SET log_transaction_sample_rate = 0;
SET log_min_error_statement = 'panic';

\getenv migrator_password DB_MIGRATOR_PASSWORD
\getenv app_password DB_APP_PASSWORD
\if :{?migrator_password}
\else
  DO $$ BEGIN RAISE EXCEPTION 'DB_MIGRATOR_PASSWORD is not set'; END $$;
\endif
\if :{?app_password}
\else
  DO $$ BEGIN RAISE EXCEPTION 'DB_APP_PASSWORD is not set'; END $$;
\endif
SELECT length(:'migrator_password') >= 24 AND length(:'app_password') >= 24
       AND :'migrator_password' <> :'app_password' AS passwords_ok \gset
\if :passwords_ok
\else
  DO $$ BEGIN RAISE EXCEPTION 'Use two different passwords of at least 24 characters'; END $$;
\endif

BEGIN;
-- Changing owners locks every table until the commit, so the backend must be stopped. If anything
-- else holds a lock, give up (nothing is changed then, so just run it again).
SET LOCAL lock_timeout = '5s';

SELECT format('CREATE ROLE %I', name)
FROM unnest(ARRAY['dirtyduty_migrator', 'dirtyduty_app']) AS name
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = name) \gexec
ALTER ROLE dirtyduty_migrator
  LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS
  PASSWORD :'migrator_password';
ALTER ROLE dirtyduty_app
  LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS
  PASSWORD :'app_password';

-- Migration V1 needs pgcrypto; it stays with the superuser, like every extension.
CREATE EXTENSION IF NOT EXISTS pgcrypto WITH SCHEMA public;

SELECT format('REVOKE ALL ON DATABASE %I FROM PUBLIC', current_database()) \gexec
SELECT format('GRANT CONNECT ON DATABASE %I TO dirtyduty_app', current_database()) \gexec
-- TEMPORARY: a migration may build a temporary table (V54 does).
SELECT format('GRANT CONNECT, TEMPORARY ON DATABASE %I TO dirtyduty_migrator', current_database())
\gexec

REVOKE ALL ON SCHEMA public FROM PUBLIC;
ALTER SCHEMA public OWNER TO dirtyduty_migrator;
GRANT USAGE ON SCHEMA public TO dirtyduty_app;

-- One by one, not REASSIGN OWNED: that is refused for the superuser that created the cluster.
-- Objects that belong to an extension, and sequences and types that follow their table, are left.
DO $$
DECLARE
  item record;
BEGIN
  FOR item IN
    SELECT CASE c.relkind
             WHEN 'S' THEN 'SEQUENCE' WHEN 'v' THEN 'VIEW'
             WHEN 'm' THEN 'MATERIALIZED VIEW' WHEN 'f' THEN 'FOREIGN TABLE' ELSE 'TABLE'
           END AS kind,
           c.oid::regclass::text AS name
    FROM pg_class c
    WHERE c.relnamespace = 'public'::regnamespace
      AND c.relkind IN ('r', 'p', 'S', 'v', 'm', 'f')
      AND c.relowner <> 'dirtyduty_migrator'::regrole
      AND NOT EXISTS (
        SELECT 1 FROM pg_depend d
        WHERE d.classid = 'pg_class'::regclass AND d.objid = c.oid
          AND (d.deptype = 'e' OR (c.relkind = 'S' AND d.deptype IN ('a', 'i'))))
    UNION ALL
    SELECT 'ROUTINE', p.oid::regprocedure::text
    FROM pg_proc p
    WHERE p.pronamespace = 'public'::regnamespace
      AND p.proowner <> 'dirtyduty_migrator'::regrole
      AND NOT EXISTS (
        SELECT 1 FROM pg_depend d
        WHERE d.classid = 'pg_proc'::regclass AND d.objid = p.oid AND d.deptype = 'e')
    UNION ALL
    SELECT CASE t.typtype WHEN 'd' THEN 'DOMAIN' ELSE 'TYPE' END, t.oid::regtype::text
    FROM pg_type t
    LEFT JOIN pg_class c ON c.oid = t.typrelid
    WHERE t.typnamespace = 'public'::regnamespace
      AND t.typowner <> 'dirtyduty_migrator'::regrole
      AND (t.typtype IN ('d', 'e', 'r') OR (t.typtype = 'c' AND c.relkind = 'c'))
      AND NOT EXISTS (
        SELECT 1 FROM pg_depend d
        WHERE d.classid = 'pg_type'::regclass AND d.objid = t.oid AND d.deptype = 'e')
  LOOP
    EXECUTE format('ALTER %s %s OWNER TO dirtyduty_migrator', item.kind, item.name);
  END LOOP;
END $$;

GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO dirtyduty_app;
-- Only Flyway writes its history. On an empty database the table comes with the first migration:
-- run this script once more after that.
DO $$
BEGIN
  IF to_regclass('public.flyway_schema_history') IS NOT NULL THEN
    REVOKE INSERT, UPDATE, DELETE ON public.flyway_schema_history FROM dirtyduty_app;
  END IF;
END $$;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO dirtyduty_app;
GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA public TO dirtyduty_app;

-- The same for whatever later migrations create.
ALTER DEFAULT PRIVILEGES FOR ROLE dirtyduty_migrator IN SCHEMA public
  GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO dirtyduty_app;
ALTER DEFAULT PRIVILEGES FOR ROLE dirtyduty_migrator IN SCHEMA public
  GRANT USAGE, SELECT ON SEQUENCES TO dirtyduty_app;
ALTER DEFAULT PRIVILEGES FOR ROLE dirtyduty_migrator IN SCHEMA public
  GRANT EXECUTE ON FUNCTIONS TO dirtyduty_app;
COMMIT;

-- What to expect: every table owned by dirtyduty_migrator, none by anyone else.
SELECT pg_get_userbyid(relowner) AS table_owner, count(*) AS tables
FROM pg_class
WHERE relnamespace = 'public'::regnamespace AND relkind IN ('r', 'p')
GROUP BY 1 ORDER BY 1;
