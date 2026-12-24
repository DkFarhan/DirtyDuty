#!/usr/bin/env bash
# Rehearses docs/security/db-least-privilege-runbook.md against a throwaway Postgres 17:
# migrate as the superuser (as before the switch), back up, create the roles and move ownership,
# run the backend tests as dirtyduty_app with Flyway as dirtyduty_migrator, then roll back.
#
#   ./scripts/db/rehearse-least-privilege.sh                  # the whole backend suite
#   ./scripts/db/rehearse-least-privilege.sh -Dtest=Foo test  # any Maven arguments
#
# Needs Docker, Java 21 and openssl. Touches nothing but its own container, which it removes.
set -euo pipefail
cd "$(dirname "$0")/../.."

NAME="dirtyduty-role-rehearsal-$$"
PORT="${REHEARSAL_PORT:-55432}"
SUPERUSER=dirtyduty_user
DB=dirtyduty_rehearsal
SUPERUSER_PASSWORD="$(openssl rand -hex 32)"
export DB_MIGRATOR_PASSWORD="$(openssl rand -hex 32)" DB_APP_PASSWORD="$(openssl rand -hex 32)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

step() { printf '\n== %s\n' "$*"; }
fail() { echo "FAILED: $*" >&2; exit 1; }
sql() { docker exec -i "$NAME" psql -X -q -At -v ON_ERROR_STOP=1 -U "$SUPERUSER" -d "${2:-$DB}" -c "$1"; }
# Logs in as one of the roles.
sql_as() {
  docker exec -i -e PGPASSWORD="$2" "$NAME" \
    psql -X -q -At -v ON_ERROR_STOP=1 -h 127.0.0.1 -U "$1" -d "$DB" -c "$3"
}
apply_roles() {
  docker exec -i -e DB_MIGRATOR_PASSWORD -e DB_APP_PASSWORD "$NAME" \
    psql -X -U "$SUPERUSER" -d "$DB" < scripts/db/least-privilege-roles.sql
}
backend_tests() {
  TEST_DB_CONTAINER="$NAME" TEST_DB_PORT="$PORT" TEST_DB_NAME="$DB" \
    TEST_DB_USERNAME="$SUPERUSER" TEST_DB_PASSWORD="$SUPERUSER_PASSWORD" \
    ./backend/scripts/test-local.sh "$@"
}
start_app_once() {
  backend_tests -q "-Dtest=FreshDatabaseMigrationSmokeTest" test > "$WORK/start.log" 2>&1 \
    || { tail -40 "$WORK/start.log"; fail "the backend did not start"; }
}

step "Start Postgres 17 on port $PORT"
docker run -d --name "$NAME" -p "127.0.0.1:$PORT:5432" \
  -e POSTGRES_DB="$DB" -e POSTGRES_USER="$SUPERUSER" -e POSTGRES_PASSWORD="$SUPERUSER_PASSWORD" \
  postgres:17-alpine >/dev/null
# Only now: a container of that name is this run's own.
trap 'docker rm -f -v "$NAME" >/dev/null 2>&1 || true; rm -rf "$WORK"' EXIT
for attempt in $(seq 1 60); do
  # Over TCP: the server that runs the init scripts only listens on the socket.
  docker exec "$NAME" pg_isready -q -h 127.0.0.1 -U "$SUPERUSER" -d "$DB" && break
  [ "$attempt" = 60 ] && fail "Postgres did not start"
  sleep 1
done

step "Migrate as the superuser, like production today"
(unset DB_MIGRATOR_USER DB_MIGRATOR_PASSWORD DB_APP_USER DB_APP_PASSWORD; start_app_once)
history="$(sql "SELECT count(*) || ' migrations, by ' || string_agg(DISTINCT installed_by, ',') FROM flyway_schema_history")"
echo "$history"
sql "INSERT INTO users (id, email, password_hash, display_name) VALUES (gen_random_uuid(), 'rehearsal@example.test', 'none', 'Rehearsal')"

step "Back up, and check the dump"
docker exec "$NAME" pg_dump -U "$SUPERUSER" -d "$DB" --format=custom > "$WORK/before.dump"
docker exec -i "$NAME" pg_restore --list < "$WORK/before.dump" | tail -2

step "Create the roles, move ownership, grant (twice: it must be repeatable)"
# With every kind of statement logging on, to see that the passwords stay out of the log.
logging=(log_statement=all log_min_duration_statement=0 log_min_duration_sample=0
  log_statement_sample_rate=1 log_transaction_sample_rate=1)
for setting in "${logging[@]}"; do sql "ALTER SYSTEM SET ${setting%=*} = '${setting#*=}'"; done
sql "SELECT pg_reload_conf()" >/dev/null
apply_roles
apply_roles >/dev/null
sql "ALTER SYSTEM RESET ALL" && sql "SELECT pg_reload_conf()" >/dev/null
[ "$(sql "SELECT count(*) FROM pg_class c WHERE relnamespace='public'::regnamespace AND relkind IN ('r','p','S','v','m') AND relowner <> 'dirtyduty_migrator'::regrole")" = 0 ] \
  || fail "something in the schema has another owner"
[ "$(sql "SELECT count(*) FROM users WHERE email='rehearsal@example.test'")" = 1 ] || fail "row lost"
docker logs "$NAME" > "$WORK/server.log" 2>&1
if grep -qF -e "$DB_APP_PASSWORD" -e "$DB_MIGRATOR_PASSWORD" "$WORK/server.log"; then
  fail "a password reached the server log"
fi

step "The app role reads rows, and can't create a table"
[ "$(sql_as dirtyduty_app "$DB_APP_PASSWORD" "SELECT count(*) FROM users")" = 1 ] || fail "app can't read"
if sql_as dirtyduty_app "$DB_APP_PASSWORD" "CREATE TABLE not_allowed (id int)" > "$WORK/ddl.log" 2>&1; then
  fail "the app role could create a table"
fi
grep "permission denied" "$WORK/ddl.log" || fail "CREATE TABLE failed for another reason"
if sql_as dirtyduty_app "$DB_APP_PASSWORD" "DELETE FROM flyway_schema_history" >/dev/null 2>&1; then
  fail "the app role could change Flyway's history"
fi

step "Backend tests: app as dirtyduty_app, Flyway as dirtyduty_migrator"
# Only for the tests of single migrations, which build a schema of their own.
sql "GRANT CREATE ON DATABASE $DB TO dirtyduty_migrator"
[ "$#" -gt 0 ] || set -- test
DB_APP_USER=dirtyduty_app DB_MIGRATOR_USER=dirtyduty_migrator backend_tests "$@"

step "Roll back: the app as the superuser again"
(unset DB_MIGRATOR_USER DB_MIGRATOR_PASSWORD DB_APP_USER DB_APP_PASSWORD; start_app_once)
echo ok

step "A backup taken after the switch restores with --no-owner --no-privileges"
docker exec "$NAME" pg_dump -U "$SUPERUSER" -d "$DB" --format=custom > "$WORK/after.dump"
sql "CREATE DATABASE restored" postgres
docker exec -i "$NAME" pg_restore -U "$SUPERUSER" -d restored --exit-on-error --no-owner --no-privileges \
  < "$WORK/after.dump"
[ "$(sql "SELECT count(*) FROM users" restored)" = "$(sql "SELECT count(*) FROM users")" ] || fail "rows differ"
echo ok

step "Rehearsal passed"
