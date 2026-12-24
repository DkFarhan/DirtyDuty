# Postgres image: operator runbook

Production runs `postgres:17-alpine` (docker-compose.production.yml). The tag is deliberately
**not** pinned by digest and **not** changed by Dependabot (it's on the ignore list): a database
image change restarts the database, and a major version change needs a dump and restore. Do both
by hand, in a quiet hour, with a fresh verified backup.

Every command below uses the production project, compose file and env file, as in README.md:

```bash
cd /opt/dirtyduty
dc() { sudo docker compose -p dirtyduty -f docker-compose.production.yml --env-file .env.production "$@"; }
```

## Minor update (17.x → 17.y, same data format)

Takes the patch releases (security fixes) for 17. About 10–30 s of API downtime.

Latest 17 release when this was written (2026-12-24), as a multi-platform tag and digest:

`postgres:17.12-alpine@sha256:84962f84a57fd2e6333de040999ad81cb6497e10bbf428579955fec06c5db325`

Check for a newer one with `docker buildx imagetools inspect postgres:17-alpine`. After step 2 below,
`dc exec -T postgres postgres --version` must show that version.

```bash
# 1. Fresh backup (variables expand inside the container), then check it.
umask 077
dump="/secure/backups/dirtyduty-pre-pg-$(date -u +%Y%m%dT%H%MZ).dump"
dc exec -T postgres sh -ec 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --format=custom' > "$dump"
pg_restore --list "$dump" | tail -3   # must list objects
# 2. Note what runs now, pull the newer 17 image, recreate only postgres.
dc exec -T postgres postgres --version
dc pull postgres
dc up -d --no-deps postgres
# 3. Check: healthy, new version, backend healthy again.
dc ps
dc exec -T postgres postgres --version
curl -fsS https://dirtyduty.app/api/auth/providers > /dev/null && echo api-ok
```

To pin afterwards (optional): replace the tag with `postgres:17.N-alpine@sha256:<digest>` from
`docker buildx imagetools inspect postgres:17-alpine`, and record it here.

## Major upgrade (17 → 18)

The data directory format changes, so the new image can't start on the old volume. Also, the
postgres 18 image keeps its data under **/var/lib/postgresql/18/docker** and declares
**/var/lib/postgresql** as its volume: mounting a volume at the old `/var/lib/postgresql/data`
path would leave the restored data outside the named volume, lost on the next recreate.

1. Announce a maintenance window (5–15 min for this data size).
2. Stop writes: `dc stop backend frontend`.
3. Dump: `dc exec -T postgres sh -ec 'pg_dumpall -U "$POSTGRES_USER"' > /secure/backups/pre-18.sql`
   (umask 077). Check it's complete (`tail` shows `PostgreSQL database cluster dump complete`)
   and copy it off the server.
4. In docker-compose.production.yml change postgres to `postgres:18-alpine` **and** the volume to
   a new name mounted at **`/var/lib/postgresql`** (e.g. `dirtyduty_postgres18:/var/lib/postgresql`).
   Leave the old volume untouched for rollback.
5. `dc up -d --no-deps postgres`, then restore:
   `dc exec -T postgres sh -ec 'psql -U "$POSTGRES_USER" -d postgres' < /secure/backups/pre-18.sql`,
   then `dc exec -T postgres sh -ec 'vacuumdb -U "$POSTGRES_USER" --all --analyze-only'`.
6. Check the data really lives in the volume: `dc exec -T postgres sh -c 'echo $PGDATA'` shows a
   path under /var/lib/postgresql, and the data survives `dc rm -sf postgres && dc up -d --no-deps postgres`.
7. `dc up -d backend frontend`. Flyway validates the schema history. Check the app.

**Rollback.** Decide before step 7 if you can: until then nothing has written to the new
database, and rolling back is just pointing the service at the old image and old volume.
After step 7, users write to the new database. Rolling back then means losing those writes
unless you carry them over:
- stop writes again (`dc stop backend frontend`),
- dump the new database (`pg_dump --format=custom` as above),
- switch back to the old image and volume,
- restore the newer data into it, if the dump is compatible. A dump from 18 may not restore
  into 17; then roll forward instead (fix the problem on 18).

Never `docker volume rm` the old volume until the new one has run for a week and a backup of it
has been restored somewhere successfully.
