# Database roles: operator runbook

Moves the running app from the PostgreSQL superuser (`POSTGRES_USER`) to two roles:

| Role | Used by | May |
| --- | --- | --- |
| `dirtyduty_migrator` | Flyway, when the backend starts | own and change the schema |
| `dirtyduty_app` | the running app | read and write rows (Flyway's history: read only), use sequences and functions |

`POSTGRES_USER` stays for backups and operator work. The roles are not created by Flyway, because
their passwords must never be in the repository. Until the four `DB_*` variables below are set, the
app keeps using `POSTGRES_USER`.

Rehearse first, on any machine with Docker and Java 21 (its own throwaway PostgreSQL 17):
`./scripts/db/rehearse-least-privilege.sh`

Before you start:

- The release that contains this file is deployed (its Compose file passes the new variables).
- It's a quiet hour, and nobody deploys until step 6 is done.
- The off-host restore test (`dirtyduty-backup-verify`) can restore a dump whose objects belong to
  `dirtyduty_migrator`: its `pg_restore` must use `--no-owner --no-privileges`, or its test
  PostgreSQL must have both roles. Otherwise the next deploy stops at the backup check.

Run everything on the server, in one shell:

```bash
cd /opt/dirtyduty
dc() { sudo docker compose -p dirtyduty -f docker-compose.production.yml --env-file .env.production "$@"; }
```

## 1. Back up, and check the backup

```bash
sudo install -d -m 700 -o root -g root /secure/backups
dump="/secure/backups/dirtyduty-pre-roles-$(date -u +%Y%m%dT%H%MZ).dump"
dc exec -T postgres sh -ec 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --format=custom' \
  | sudo sh -c "umask 077; cat > '$dump'"
sudo cat "$dump" | dc exec -T postgres pg_restore --list | tail -3   # must list objects
```

Copy it off the server too.

## 2. Add the passwords to the env file

Hex passwords need no quoting. Nothing is printed. The backend doesn't read them until step 5.

```bash
sudo cp -p .env.production .env.production.pre-roles
sudo sh -c '
  set -eu; umask 077
  ! grep -qE "^DB_(APP|MIGRATOR)_" .env.production || { echo "already set"; exit 1; }
  printf "\nDB_APP_USER=dirtyduty_app\nDB_APP_PASSWORD=%s\nDB_MIGRATOR_USER=dirtyduty_migrator\nDB_MIGRATOR_PASSWORD=%s\n" \
    "$(openssl rand -hex 32)" "$(openssl rand -hex 32)" >> .env.production'
sudo stat -c '%U:%G %a' .env.production   # root:root 600
```

## 3. Copy the role script to the server

From your machine, `scripts/db/least-privilege-roles.sql` of the deployed release, to
`/tmp/least-privilege-roles.sql`. Compare `sha256sum` on both sides.

## 4. Stop the backend, create the roles, move ownership, grant

The API is down from here until step 5 is healthy, about 1–2 minutes. The backend must be stopped:
changing owners locks every table until it's done.

```bash
dc stop backend
sudo sh -c '
  set -eu
  value() { sed -n "s/^$1=//p" /opt/dirtyduty/.env.production; }
  export DB_APP_PASSWORD="$(value DB_APP_PASSWORD)" DB_MIGRATOR_PASSWORD="$(value DB_MIGRATOR_PASSWORD)"
  docker exec -i -e DB_APP_PASSWORD -e DB_MIGRATOR_PASSWORD dirtyduty-postgres-1 \
    sh -c "psql -X -U \"\$POSTGRES_USER\" -d \"\$POSTGRES_DB\"" < /tmp/least-privilege-roles.sql'
```

The last lines must show one owner, `dirtyduty_migrator`, for every table. The script:

- changes everything in one transaction, or nothing. If it stops on a lock timeout, run it again;
- moves the objects one by one. `REASSIGN OWNED BY` is refused for the user that created the
  cluster, because the system catalogs belong to it. Extensions stay with the superuser;
- can be run again at any time, and keeps the passwords out of the server log.

If the script keeps failing, do the Rollback below: it brings the backend back as it was.

## 5. Switch the backend

```bash
dc up -d --no-deps backend
dc ps backend   # wait for "healthy"
```

## 6. Check

```bash
# The app role is connected; the superuser isn't, apart from this command.
dc exec -T postgres sh -ec 'psql -X -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "
  SELECT usename, count(*) FROM pg_stat_activity WHERE datname = current_database() GROUP BY 1"'
# Flyway ran as the migrator: no error in the log, and it validated every migration.
dc logs --since 10m backend | grep -iE 'flyway|migrat|permission denied'
# The app role can't create a table: "permission denied for schema public".
sudo sh -c '
  export PGPASSWORD="$(sed -n "s/^DB_APP_PASSWORD=//p" /opt/dirtyduty/.env.production)"
  docker exec -e PGPASSWORD dirtyduty-postgres-1 sh -c "psql -X -h 127.0.0.1 -U dirtyduty_app \
    -d \"\$POSTGRES_DB\" -c \"CREATE TABLE not_allowed (id int)\""'
curl -fsS https://dirtyduty.app/api/auth/providers > /dev/null && echo api-ok
```

Then in the app: sign in, finish a chore, open Progress, change a setting. Clean up:
`rm /tmp/least-privilege-roles.sql`, and once you're happy `sudo rm .env.production.pre-roles`.

The next release with a migration shows `dirtyduty_migrator` as `installed_by` in
`flyway_schema_history`.

## Rollback

```bash
sudo sed -i -E '/^DB_(APP|MIGRATOR)_(USER|PASSWORD)=/d' .env.production
dc up -d --no-deps backend
```

Deploying a release from before this file has the same effect on the app: its Compose file doesn't pass
the `DB_*` variables. Repeat step 6 after the next newer release.

The app is the superuser again; leave the roles and the ownership as they are. Before switching
back later, do steps 2 to 6 again: step 4 also takes over anything created meanwhile.

# PostgreSQL's own container: operator step

A deploy never recreates PostgreSQL, so its service is unchanged in this release. Caddy and the
frontend already have no network in common with it. This moves it to the `data` network, which has no
way out, and gives it the limits the other containers have. It needs one short database restart.

1. Prepare a release with this change to `docker-compose.production.yml`:

   ```yaml
     postgres:
       # ... image, environment, volumes and healthcheck stay as they are
       user: "70:70" # postgres in the alpine image; it already owns the data
       networks:
         - data
       security_opt:
         - no-new-privileges:true
       cap_drop:
         - ALL
       mem_limit: 1g
       pids_limit: 256
     backend:
       networks: # without "default"
         - edge
         - data
   ```

2. **Before** deploying it, connect the running PostgreSQL to the new network (no restart).
   Without this, the new backend can't find the database and the deploy rolls back:

   ```bash
   sudo docker network connect --alias postgres dirtyduty_data dirtyduty-postgres-1
   ```

3. Deploy the release. PostgreSQL keeps running as it is.
4. Take a backup (step 1 above), then recreate PostgreSQL with its new settings, 10–30 s of API
   downtime: `dc up -d --no-deps postgres`
5. Check `dc ps`, the API as in step 6 above, and that it has no way out:
   `dc exec -T postgres nc -zw3 1.1.1.1 443 || echo no-way-out`

Rollback: put the previous `postgres` and `backend` settings back in a release. Before deploying it,
run `sudo docker network connect --alias postgres dirtyduty_default dirtyduty-postgres-1`; after it,
`dc up -d --no-deps postgres`.
