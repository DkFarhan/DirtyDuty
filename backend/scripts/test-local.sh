#!/usr/bin/env bash
# Runs the backend tests against a throwaway database, never the dev database "dirtyduty".
#
#   ./scripts/test-local.sh                    # ./mvnw -B clean verify
#   ./scripts/test-local.sh -Dtest=Foo test    # any Maven arguments
#
# Creates dirtyduty_test_<timestamp> in the local Postgres container (backend/docker-compose.yml),
# runs Maven with the ci profile pointed at it, and drops it afterwards, even on failure.
#
# Another throwaway Postgres: TEST_DB_CONTAINER, TEST_DB_PORT, TEST_DB_USERNAME, TEST_DB_PASSWORD, and
# TEST_DB_NAME for a database already there (kept afterwards; never in the dev container).
# scripts/db/rehearse-least-privilege.sh uses these.
set -euo pipefail
cd "$(dirname "$0")/.."

CONTAINER="${TEST_DB_CONTAINER:-dirty-duty-postgres}"
DB_USER="${TEST_DB_USERNAME:-dirtyduty_user}"
DB_PASS="${TEST_DB_PASSWORD:-dirtyduty_dev_password}"
DB_PORT="${TEST_DB_PORT:-5432}"
DB_NAME="${TEST_DB_NAME:-dirtyduty_test_$(date +%s)_$$}"

psql_admin() { docker exec "$CONTAINER" psql -q -U "$DB_USER" -d postgres -v ON_ERROR_STOP=1 -c "$1"; }

if [ -n "${TEST_DB_NAME:-}" ]; then
  if [ "$CONTAINER" = dirty-duty-postgres ] || [ "$DB_PORT" = 5432 ]; then
    echo "TEST_DB_NAME is only for a separate throwaway Postgres on another port." >&2
    exit 1
  fi
  # The database Maven uses must be the one in that container.
  if ! docker port "$CONTAINER" 5432/tcp | grep -qE ":$DB_PORT\$"; then
    echo "Container $CONTAINER doesn't serve port $DB_PORT." >&2
    exit 1
  fi
else
  psql_admin "CREATE DATABASE $DB_NAME"
  trap 'psql_admin "DROP DATABASE IF EXISTS $DB_NAME WITH (FORCE)" || true' EXIT
fi

if [ "$#" -eq 0 ]; then set -- clean verify; fi
env -u SPRING_PROFILES_ACTIVE \
  SPRING_PROFILES_ACTIVE=ci \
  DB_URL="jdbc:postgresql://localhost:$DB_PORT/$DB_NAME" \
  DB_USERNAME="$DB_USER" \
  DB_PASSWORD="$DB_PASS" \
  ./mvnw -B "$@"
