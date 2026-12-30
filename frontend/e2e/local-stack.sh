#!/usr/bin/env bash
# One local command for the browser suite: `pnpm e2e:local` (from frontend/).
#
# Starts a throwaway stack that never touches the dev database or the usual dev ports:
#   - Postgres and Mailpit in their own Docker containers (removed afterwards),
#   - the backend on :8090 with the ci profile, email verification on and mail going to Mailpit,
#   - a production build of the frontend on :3002,
# then runs Playwright against it. Extra arguments go to `playwright test`.
# E2E_KEEP=1 leaves the stack running afterwards (stop it with E2E_STOP=1 pnpm e2e:local).
#
# `pnpm help:pictures` (E2E_STORY=1) uses the same stack to take the help center's pictures. There
# Postgres and the backend run on a clock that e2e/help-guides/ sets (.stack/clock/offset), so the
# sample home always lives on the same day. Arguments are guide ids.
set -euo pipefail

FRONTEND_DIR="$(cd "$(dirname "$0")/.." && pwd)"
BACKEND_DIR="$FRONTEND_DIR/../backend"
STATE_DIR="$FRONTEND_DIR/e2e/.stack"
PG_PORT="${E2E_PG_PORT:-55432}"
SMTP_PORT="${E2E_SMTP_PORT:-51025}"
MAILPIT_PORT="${E2E_MAILPIT_PORT:-58025}"
API_PORT=8090
WEB_PORT=3002
# CI passes its own Postgres service (E2E_DB_URL, E2E_DB_USERNAME, E2E_DB_PASSWORD) and a built
# backend jar (E2E_BACKEND_JAR); locally the script starts a Postgres container and runs from source.
DB_URL="${E2E_DB_URL:-}"
DB_USERNAME="${E2E_DB_USERNAME:-dirtyduty_e2e}"
DB_PASSWORD="${E2E_DB_PASSWORD:-$(openssl rand -hex 16)}"
MAILPIT_IMAGE="axllent/mailpit:v1.35.1"
PG_NAME=dirtyduty-e2e-postgres
MAIL_NAME=dirtyduty-e2e-mailpit
API_NAME=dirtyduty-e2e-backend
NETWORK=dirtyduty-e2e
STORY="${E2E_STORY:-}"
mkdir -p "$STATE_DIR"

# Stops a process this script started and everything it started (mvnw forks the JVM, pnpm forks
# next). Only PIDs from our own pidfiles: nothing else listening on these ports is touched.
kill_tree() {
  local child
  for child in $(pgrep -P "$1" 2>/dev/null); do kill_tree "$child"; done
  kill "$1" 2>/dev/null || true
}

stop_stack() {
  for pidfile in "$STATE_DIR"/*.pid; do
    [ -f "$pidfile" ] || continue
    kill_tree "$(cat "$pidfile")"
    rm -f "$pidfile"
  done
  docker rm -f "$PG_NAME" "$MAIL_NAME" "$API_NAME" >/dev/null 2>&1 || true
  docker network rm "$NETWORK" >/dev/null 2>&1 || true
  # Processes take a moment to let go of their ports.
  for _ in $(seq 1 30); do
    lsof -tiTCP:$API_PORT -sTCP:LISTEN >/dev/null 2>&1 || lsof -tiTCP:$WEB_PORT -sTCP:LISTEN >/dev/null 2>&1 || break
    sleep 1
  done
}

if [ "${E2E_STOP:-}" = "1" ]; then
  stop_stack
  exit 0
fi

for port in $API_PORT $WEB_PORT; do
  if lsof -iTCP:$port -sTCP:LISTEN >/dev/null 2>&1; then
    echo "Port $port is in use; stop whatever runs there first (or E2E_STOP=1 pnpm e2e:local)." >&2
    exit 1
  fi
done

[ "${E2E_KEEP:-}" = "1" ] || trap stop_stack EXIT

# Email verification only starts with authenticated SMTP over mandatory, verified STARTTLS (see
# AuthFeatureConfiguration). Mailpit gets a short-lived certificate for localhost that only this
# backend JVM trusts, and accepts any SMTP login; the password is generated per run.
CERT_DIR="$STATE_DIR/certs"
MAIL_ARGS=()
if [ "$STORY" = "1" ]; then
  # One small image for Postgres and the backend, with the settable clock preloaded.
  CLOCK_DIR="$STATE_DIR/clock"
  mkdir -p "$CLOCK_DIR" && echo "+0" >"$CLOCK_DIR/offset"
  CLOCK_ARGS=(--network "$NETWORK" -v "$CLOCK_DIR:/clock:ro"
    -e LD_PRELOAD=/usr/local/lib/story-clock.so -e STORY_CLOCK_FILE=/clock/offset)
  echo "Preparing the story clock..."
  docker build -q -t dirtyduty-e2e-clock "$FRONTEND_DIR/e2e/help-guides/clock" >/dev/null
  docker rm -f "$PG_NAME" "$MAIL_NAME" "$API_NAME" >/dev/null 2>&1 || true
  docker network rm "$NETWORK" >/dev/null 2>&1 || true
  docker network create "$NETWORK" >/dev/null
  MAIL_ARGS=(--network "$NETWORK")
fi
rm -rf "$CERT_DIR" && mkdir -p "$CERT_DIR"
new_cert() {
  "$@" req -x509 -newkey rsa:2048 -nodes -subj "/CN=localhost" -days "$CERT_DAYS" \
    -addext "subjectAltName=DNS:localhost,DNS:$MAIL_NAME" \
    -keyout "$CERT_OUT/key.pem" -out "$CERT_OUT/cert.pem" 2>/dev/null
}
if [ "$STORY" = "1" ]; then
  # Valid on the story's day, whichever side of today it is.
  echo "$((1577836800 - $(date +%s)))" >"$CERT_DIR/offset" # January 1, 2020
  CERT_DAYS=36500 CERT_OUT=/certs new_cert docker run --rm --user "$(id -u):$(id -g)" -v "$CERT_DIR:/certs" \
    -e LD_PRELOAD=/usr/local/lib/story-clock.so -e STORY_CLOCK_FILE=/certs/offset \
    --entrypoint openssl dirtyduty-e2e-clock
else
  CERT_DAYS=2 CERT_OUT="$CERT_DIR" new_cert openssl
fi
chmod 644 "$CERT_DIR/key.pem"
STORE_PASS="$(openssl rand -hex 16)"
keytool -importcert -noprompt -alias e2e-mailpit -file "$CERT_DIR/cert.pem" \
  -keystore "$CERT_DIR/truststore.p12" -storetype PKCS12 -storepass "$STORE_PASS" >/dev/null 2>&1
SMTP_PASS="$(openssl rand -hex 16)"

docker rm -f "$PG_NAME" "$MAIL_NAME" >/dev/null 2>&1 || true
echo "Starting Mailpit..."
docker run -d --name "$MAIL_NAME" ${MAIL_ARGS[@]+"${MAIL_ARGS[@]}"} -p "127.0.0.1:$SMTP_PORT:1025" -p "127.0.0.1:$MAILPIT_PORT:8025" \
  -v "$CERT_DIR:/certs:ro" -e MP_SMTP_TLS_CERT=/certs/cert.pem -e MP_SMTP_TLS_KEY=/certs/key.pem \
  -e MP_SMTP_REQUIRE_STARTTLS=true -e MP_SMTP_AUTH_ACCEPT_ANY=true \
  "$MAILPIT_IMAGE" >/dev/null
if [ "$STORY" = "1" ]; then
  echo "Starting a throwaway Postgres on the story clock..."
  docker run -d --name "$PG_NAME" "${CLOCK_ARGS[@]}" \
    -e POSTGRES_DB=dirtyduty_e2e -e POSTGRES_USER="$DB_USERNAME" -e POSTGRES_PASSWORD="$DB_PASSWORD" \
    dirtyduty-e2e-clock >/dev/null
  DB_URL="jdbc:postgresql://$PG_NAME:5432/dirtyduty_e2e"
elif [ -z "$DB_URL" ]; then
  echo "Starting a throwaway Postgres..."
  docker run -d --name "$PG_NAME" -p "127.0.0.1:$PG_PORT:5432" \
    -e POSTGRES_DB=dirtyduty_e2e -e POSTGRES_USER="$DB_USERNAME" -e POSTGRES_PASSWORD="$DB_PASSWORD" \
    postgres:17-alpine >/dev/null
  DB_URL="jdbc:postgresql://localhost:$PG_PORT/dirtyduty_e2e"
fi
if [ -z "${E2E_DB_URL:-}" ]; then
  for attempt in $(seq 1 60); do
    docker exec "$PG_NAME" pg_isready -h localhost -U "$DB_USERNAME" -d dirtyduty_e2e >/dev/null 2>&1 && break
    if [ "$(docker inspect -f '{{.State.Running}}' "$PG_NAME" 2>/dev/null)" != "true" ] || [ "$attempt" = 60 ]; then
      echo "Postgres did not start; its log:" >&2
      docker logs "$PG_NAME" >&2 || true
      exit 1
    fi
    sleep 1
  done
fi

echo "Starting the backend on :$API_PORT (log: e2e/.stack/backend.log)..."
TRUST=(
  "-Djavax.net.ssl.trustStore=$CERT_DIR/truststore.p12"
  "-Djavax.net.ssl.trustStoreType=PKCS12"
  "-Djavax.net.ssl.trustStorePassword=$STORE_PASS"
)
(
  cd "$BACKEND_DIR"
  if [ "$STORY" = "1" ]; then
    jar="${E2E_BACKEND_JAR:-}"
    if [ -z "$jar" ]; then
      ./mvnw -q -DskipTests package
      jar="$(ls target/*.jar | head -1)"
    fi
    cp "$jar" "$STATE_DIR/backend.jar"
    # The scheduled jobs run every few seconds, so a jump to the next week closes the last one.
    # No keep-alive: a jump makes idle connections look a day old, and Tomcat would drop them mid-use.
    exec docker run --rm --name "$API_NAME" "${CLOCK_ARGS[@]}" -p "127.0.0.1:$API_PORT:$API_PORT" \
      -v "$STATE_DIR/backend.jar:/backend.jar:ro" -v "$CERT_DIR:$CERT_DIR:ro" \
      -e SPRING_PROFILES_ACTIVE=ci -e DB_URL="$DB_URL" -e DB_USERNAME="$DB_USERNAME" -e DB_PASSWORD="$DB_PASSWORD" \
      -e SERVER_PORT=$API_PORT -e FRONTEND_ORIGINS="http://localhost:$WEB_PORT" -e APP_BASE_URL="http://localhost:$WEB_PORT" \
      -e EMAIL_VERIFICATION_ENABLED=true -e EMAIL_VERIFICATION_DELIVERY_ENABLED=true \
      -e MAIL_HOST="$MAIL_NAME" -e MAIL_PORT=1025 -e MAIL_USERNAME=e2e -e MAIL_PASSWORD="$SMTP_PASS" \
      -e MAIL_FROM_ADDRESS=noreply@e2e.test -e NOTIFICATION_SCHEDULER_DELAY=2000 \
      -e PROGRESS_WEEK_CLOSE_CRON="*/2 * * * * *" -e PROGRESS_WEEK_CLOSE_STARTUP_DELAY=1000 \
      -e CHORE_GENERATION_CRON="*/2 * * * * *" -e CHORE_GENERATION_STARTUP_DELAY=1000 \
      -e PROGRESS_RECONCILE_CRON="*/2 * * * * *" -e PROGRESS_RECONCILE_STARTUP_DELAY=1000 \
      -e SERVER_TOMCAT_MAX_KEEP_ALIVE_REQUESTS=1 \
      dirtyduty-e2e-clock java "${TRUST[@]}" -jar /backend.jar
  fi
  export SPRING_PROFILES_ACTIVE=ci DB_URL DB_USERNAME DB_PASSWORD \
    SERVER_PORT=$API_PORT FRONTEND_ORIGINS="http://localhost:$WEB_PORT" APP_BASE_URL="http://localhost:$WEB_PORT" \
    EMAIL_VERIFICATION_ENABLED=true EMAIL_VERIFICATION_DELIVERY_ENABLED=true \
    MAIL_HOST=localhost MAIL_PORT=$SMTP_PORT MAIL_USERNAME=e2e MAIL_PASSWORD="$SMTP_PASS" \
    MAIL_FROM_ADDRESS=noreply@e2e.test
  if [ -n "${E2E_BACKEND_JAR:-}" ]; then
    exec java "${TRUST[@]}" -jar "$E2E_BACKEND_JAR"
  else
    # spring-boot:run takes the JVM flags as one space-separated string.
    exec ./mvnw -q spring-boot:run -Dspring-boot.run.jvmArguments="${TRUST[*]}"
  fi
) >"$STATE_DIR/backend.log" 2>&1 &
echo $! >"$STATE_DIR/backend.pid"

echo "Building the frontend (production)..."
(
  cd "$FRONTEND_DIR"
  # The same support address everywhere, also where no .env.local has one (CI).
  NEXT_PUBLIC_API_BASE_URL="http://localhost:$API_PORT" NEXT_PUBLIC_SUPPORT_EMAIL="support@example.com" \
    NEXT_TELEMETRY_DISABLED=1 pnpm build >"$STATE_DIR/build.log" 2>&1
)
(
  cd "$FRONTEND_DIR"
  NEXT_TELEMETRY_DISABLED=1 exec pnpm start --port $WEB_PORT
) >"$STATE_DIR/frontend.log" 2>&1 &
echo $! >"$STATE_DIR/frontend.pid"

echo "Waiting for the backend and frontend..."
ready=""
for _ in $(seq 1 150); do
  if curl -sf -o /dev/null "http://localhost:$API_PORT/api/auth/csrf" && curl -sf -o /dev/null "http://localhost:$WEB_PORT/"; then
    ready=1
    break
  fi
  sleep 2
done
if [ -z "$ready" ]; then
  echo "The stack did not come up; last backend log lines:" >&2
  tail -n 60 "$STATE_DIR/backend.log" >&2
  exit 1
fi

cd "$FRONTEND_DIR"
# One console log per run (e2e/console-summary.mjs reads it); the fixtures only append.
rm -f "$STATE_DIR/console.jsonl"
export E2E_BASE_URL="http://localhost:$WEB_PORT" E2E_API_URL="http://localhost:$API_PORT" \
  E2E_MAILPIT_URL="http://localhost:$MAILPIT_PORT"
if [ "$STORY" = "1" ]; then
  HELP_GUIDES="$*" pnpm exec playwright test --config e2e/help-guides/playwright.config.ts
else
  pnpm exec playwright test "$@"
fi
