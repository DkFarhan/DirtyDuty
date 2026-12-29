import { execFileSync } from "node:child_process"
import { mkdirSync, readFileSync, writeFileSync } from "node:fs"
import path from "node:path"
import { API_URL } from "../support/api"

/**
 * The day the sample home lives on. The throwaway stack's Postgres and backend run on a clock this
 * file sets (see clock/Dockerfile), and the browser gets the same time, so a picture taken today
 * and one taken next month show the same dates.
 */
export const STORY_ZONE = "America/New_York"
/** Thursday, April 15, 2027, 10:00 in New York: midweek, so there is a week to look at. */
export const STORY_NOW = new Date("2027-04-15T10:00:00-04:00")
/** The Monday the home was started, four full weeks earlier (just after the clocks changed). */
export const STORY_START = new Date("2027-03-15T09:00:00-04:00")

export const STACK_DIR = path.join(__dirname, "..", ".stack")
const OFFSET_FILE = path.join(STACK_DIR, "clock", "offset")
const POSTGRES = "dirtyduty-e2e-postgres"

const BACKEND = "dirtyduty-e2e-backend"

const pause = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms))

/** Moves the backend and database to `time`; it runs on from there. */
export async function setStoryTime(time: Date) {
  // Twenty seconds into the minute, so a slower or faster run still shows the same minute.
  const seconds = Math.round((time.getTime() - Date.now()) / 1000) + 20
  mkdirSync(path.dirname(OFFSET_FILE), { recursive: true })
  writeFileSync(OFFSET_FILE, `${seconds < 0 ? "" : "+"}${seconds}`)
  // Both reread the file several times a second; go on when they have moved.
  for (let attempt = 0; attempt < 100; attempt++) {
    await pause(100)
    // The jump itself can cut off the request that is under way.
    const response = await fetch(`${API_URL}/api/auth/providers`).catch(() => null)
    if (!response) continue
    const backend = new Date(response.headers.get("date")!)
    if (offBy(backend) < 3000 && offBy(new Date(sql("SELECT now()::text"))) < 3000) return
  }
  throw new Error("The throwaway stack's clock didn't move. Is it running with E2E_STORY=1?")
}

/**
 * Back to the day the home was started. The backend plans its next jobs by the clock, so after a
 * step back in time it would wait a month to close a week: it has to start again.
 */
export async function restartStory() {
  const beenLater = storyTime().getTime() > STORY_START.getTime() + 60_000
  if (!beenLater) return setStoryTime(STORY_START)
  const seconds = Math.round((STORY_START.getTime() - Date.now()) / 1000)
  writeFileSync(OFFSET_FILE, `${seconds < 0 ? "" : "+"}${seconds}`)
  execFileSync("docker", ["restart", BACKEND])
  for (let attempt = 0; attempt < 120; attempt++) {
    const up = await fetch(`${API_URL}/api/auth/providers`).catch(() => null)
    if (up?.ok) return setStoryTime(STORY_START)
    await pause(1000)
  }
  throw new Error("The throwaway stack's backend didn't come back")
}

const offBy = (time: Date) => Math.abs(time.getTime() - storyTime().getTime())

/** What the backend's clock should say now. */
function storyTime(): Date {
  return new Date(Date.now() + Number(readFileSync(OFFSET_FILE, "utf8")) * 1000)
}

export function sql(statement: string): string {
  return execFileSync(
    "docker",
    [
      "exec",
      "-i",
      POSTGRES,
      "sh",
      "-c",
      'psql -qtA -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" "$POSTGRES_DB"',
    ],
    { input: statement, encoding: "utf8" },
  ).trim()
}

const EACH_TABLE = `SELECT tablename FROM pg_tables
  WHERE schemaname = 'public' AND tablename <> 'flyway_schema_history'`

/** "empty" is the app before anyone signed up; "filled" is the sample home. */
export type Snapshot = "empty" | "filled"

/** Keeps a copy of everything as it is at one moment, inside the same throwaway database. */
export function saveSnapshot(name: Snapshot) {
  sql(`
    BEGIN ISOLATION LEVEL REPEATABLE READ;
    SET LOCAL client_min_messages = warning;
    DROP SCHEMA IF EXISTS ${name} CASCADE;
    CREATE SCHEMA ${name};
    DO $$ DECLARE t text; BEGIN
      FOR t IN ${EACH_TABLE} LOOP
        EXECUTE format('CREATE TABLE ${name}.%I AS TABLE public.%I', t, t);
      END LOOP;
    END $$;
    COMMIT;`)
}

/** Puts a snapshot back, so no guide sees what another one tapped. */
export async function restoreSnapshot(name: Snapshot) {
  const statement = `
    BEGIN;
    SET LOCAL client_min_messages = warning;
    SET LOCAL session_replication_role = replica;
    DO $$ DECLARE t text; cols text; BEGIN
      FOR t IN ${EACH_TABLE} LOOP
        EXECUTE format('TRUNCATE public.%I CASCADE', t);
      END LOOP;
      FOR t IN ${EACH_TABLE} LOOP
        SELECT string_agg(quote_ident(column_name), ',') INTO cols
          FROM information_schema.columns
          WHERE table_schema = 'public' AND table_name = t AND is_generated = 'NEVER';
        EXECUTE format('INSERT INTO public.%I (%s) OVERRIDING SYSTEM VALUE SELECT %s FROM ${name}.%I',
          t, cols, cols, t);
      END LOOP;
    END $$;
    COMMIT;`
  // The backend's scheduled jobs can hold a table for a moment.
  for (let attempt = 1; ; attempt++) {
    try {
      sql(statement)
      return
    } catch (error) {
      if (attempt === 5) throw error
      await pause(500)
    }
  }
}
