# Postgres image: operator runbook

Production runs `postgres:17-alpine` (docker-compose.production.yml). The tag is deliberately
**not** pinned by digest and **not** changed by Dependabot (it's on the ignore list): a database
image change restarts the database, and a major version change needs a dump and restore. Do both
by hand, in a quiet hour, with a fresh verified backup.

## Minor update (17.x → 17.y, same data format)

Takes the patch releases (security fixes) for 17. About 10–30 s of API downtime.

```bash
cd /opt/dirtyduty                       # wherever the production compose project lives
# 1. Fresh backup, then check it (the same verifier the deploy uses).
docker compose -f docker-compose.production.yml exec -T postgres \
  pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc > "backup-$(date -u +%Y%m%dT%H%MZ).dump"
sudo /usr/local/sbin/dirtyduty-backup-verify   # or pg_restore --list on the dump at least
# 2. Note what runs now, pull the newer 17 image, recreate only postgres.
docker compose -f docker-compose.production.yml exec -T postgres postgres --version
docker compose -f docker-compose.production.yml pull postgres
docker compose -f docker-compose.production.yml up -d --no-deps postgres
# 3. Check: healthy, new version, backend healthy again.
docker compose -f docker-compose.production.yml ps
docker compose -f docker-compose.production.yml exec -T postgres postgres --version
curl -fsS https://dirtyduty.app/api/auth/providers > /dev/null && echo api-ok
```

To pin afterwards (optional): replace the tag with `postgres:17.N-alpine@sha256:<digest>` from
`docker buildx imagetools inspect postgres:17-alpine`, and record it here.

## Major upgrade (17 → 18)

The data directory format changes, so the new image can't start on the old volume.

1. Announce a maintenance window (5–15 min for this data size).
2. Stop the backend (`docker compose ... stop backend`) so nothing writes.
3. `pg_dumpall` (or `pg_dump -Fc`) to a file; verify it; copy it off the server.
4. Rename the volume's use: change the compose service to the new image **and a new volume
   name**, keeping the old volume untouched for rollback.
5. Start postgres on the new volume, restore the dump, run `ANALYZE`.
6. Start the backend; Flyway validates the schema history. Check the app.
7. Rollback: point the service back at the old image and the old volume.

Never `docker volume rm` the old volume until the new one has run for a week and a backup of it
has been restored somewhere successfully.
