# DirtyDuty

Household chore app. Frontend-specific rules are in `frontend/CLAUDE.md`.

## Layout

- `frontend/`: Next.js, React, Tailwind, shadcn/Base UI; pnpm; Vitest, ESLint, Prettier.
- `backend/`: Spring Boot, Java 21, JPA, PostgreSQL, Flyway (`src/main/resources/db/migration/`),
  Spring Session JDBC, web-push, mail; Maven wrapper; Spotless (google-java-format).
- Infra: `docker-compose*.yml`, `caddy/`, `scripts/` (production deploy helpers),
  `.github/workflows/` (CI, CodeQL, Dependency Review, Publish ARM64 images, Deploy production).

## Local dev

- Frontend: `cd frontend && pnpm dev --port 3001` (plain `pnpm dev` starts on :3000, which the
  backend's CORS setting rejects).
- Backend on **:8080**, from `backend/` with `.env.local` sourced; it must allow the :3001 origin
  or the app shows "Unable to verify your session":
  `set -a; . ./.env.local; set +a; FRONTEND_ORIGINS=http://localhost:3001 ./mvnw spring-boot:run`
- The local dev DB `dirtyduty` holds real data. Don't write test data into it.

## Tests

- Backend: **only** through `backend/scripts/test-local.sh` (scratch DB, ci profile), e.g.
  `./scripts/test-local.sh -Dtest=Foo test`. A hook blocks plain `./mvnw test|verify|install|package`.
  See the `backend-test` skill. Run `./mvnw spotless:apply` before finishing Java changes.
- Frontend: `cd frontend && pnpm lint && pnpm typecheck && pnpm test` (plus `pnpm format:check`).
- Keep tests lean: add or run only what the change needs.

## Migrations

- Forward-only. Never edit, rename or delete a migration that is on `origin/main` (a hook blocks
  it); add a new one with `/new-migration`.
- A migration makes rolling the backend back unsafe, so fix problems forward with a new release.

## Git

- Never stage the root `node_modules/`, root `pnpm-lock.yaml`, `skills-lock.json`, or notes `.md`
  files (handoffs, reviews, READMEs for media, etc.).
- Stage `backend/`, `frontend/`, and only the specific other paths a change needs, by name.
  No `git add -A` / `git add .`.

## Deploy

- Deploy only after both **CI** and **Publish ARM64 images** are green for the commit.

## UI consistency

- One serif title font everywhere: **Libre Baskerville**. Body text: **Inter**.
- Big Shoulders, Instrument Sans and Nothing You Could Do are an approved exception to the
  one-serif-title rule, for all public pages in `frontend/app/(landing)` (`/`, `/help`,
  `/roommates`, `/couples`, `/families`, `/about`).
- Design every screen in both dark and light mode.

## Claude Code setup

- `.claude/settings.json`: hooks in `.claude/hooks/` (Maven test guard, migration/.env guard,
  Prettier on edited frontend files).
- Skills: `backend-test`, `new-migration`. Agent: `spring-concurrency-reviewer` for backend diffs.
- Personal overrides go in `.claude/settings.local.json` (gitignored).
