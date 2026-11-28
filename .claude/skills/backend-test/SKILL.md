---
name: backend-test
description: Run the Spring Boot backend tests safely (scratch DB via backend/scripts/test-local.sh, never the dev DB) — all tests, one class, or one method — and apply Spotless before finishing. Use whenever backend tests or a Maven build with tests need to run.
---

# Backend tests

Plain `./mvnw test` / `verify` / `install` / `package` uses the default profile and writes test users
and households into the dev database `dirtyduty`, which holds real data. A hook blocks those
commands. Always go through the script, which creates `dirtyduty_test_<timestamp>` in the
`dirty-duty-postgres` container, runs Maven with the `ci` profile against it, and drops it afterwards
(even on failure).

Prerequisite: the local Postgres container is running (`docker compose up -d` in `backend/`).

Run from `backend/`; any arguments are passed to `./mvnw -B`:

```bash
cd backend
./scripts/test-local.sh                                  # everything: clean verify
./scripts/test-local.sh -Dtest=ChoreServiceTest test     # one class
./scripts/test-local.sh -Dtest='ChoreServiceTest#completesOccurrence' test   # one method
./scripts/test-local.sh -Dtest='Notification*Test' test  # a pattern
```

Run the narrowest set that covers the change, then the full suite before a PR if the change touches
shared code (scheduler, security, migrations).

A build that doesn't need tests may call Maven directly with `-DskipTests`, e.g.
`./mvnw -B -DskipTests package`.

## Before finishing

```bash
cd backend && ./mvnw spotless:apply
```

CI runs the Spotless check (google-java-format), so apply it before committing any Java change.
