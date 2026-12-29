import { existsSync, readFileSync, writeFileSync } from "node:fs"
import path from "node:path"
import type { BrowserContext } from "@playwright/test"
import { Api, newPassword, verificationCode, type ApiUser } from "../support/api"
import type { AssignmentDTO } from "../../lib/household/chores"
import {
  STACK_DIR,
  STORY_NOW,
  STORY_START,
  STORY_ZONE,
  restoreSnapshot,
  saveSnapshot,
  restartStory,
  setStoryTime,
  sql,
} from "./story"

/**
 * The one sample home every picture shows: Maple Street, with Maya (owner), Sam (admin) and Leo
 * (member). It is filled through the app's own API, day by day on the story clock, so the streak,
 * points, medals and notifications are the ones the app itself gave them.
 */
export type Person = "Maya" | "Sam" | "Leo"
const PEOPLE: readonly Person[] = ["Maya", "Sam", "Leo"]

type StorageState = Awaited<ReturnType<BrowserContext["storageState"]>>
type Resident = { userId: string; password: string; session: StorageState }
export type Home = { householdId: string; inviteToken: string; people: Record<Person, Resident> }

const HOME_FILE = path.join(STACK_DIR, "help-home.json")

export const emailOf = (name: string) => `${name.toLowerCase()}@example.com`

const HOUR = 60 * 60 * 1000
const DAY = 24 * HOUR
/** `hour` o'clock in New York, `days` after the home was started. The story has no clock change. */
const at = (days: number, hour: number) =>
  new Date(STORY_START.getTime() + days * DAY + (hour - 9) * HOUR)
const dayOf = (time: Date) =>
  new Intl.DateTimeFormat("en-CA", { timeZone: STORY_ZONE }).format(time)
const LAST_DAY = Math.floor((STORY_NOW.getTime() - STORY_START.getTime()) / DAY)

/** The app picks a few things by user id (the greeting on Home), so these stay the same every run. */
const USER_IDS: Record<Person, string> = {
  Maya: "00000000-0000-4000-8000-000000000002",
  Sam: "00000000-0000-4000-8000-000000000001",
  Leo: "00000000-0000-4000-8000-000000000003",
}

/** Gives a person who has just signed up their fixed id, everywhere it is stored. */
function fixUserId(from: string, to: string) {
  sql(`
    BEGIN;
    SET LOCAL session_replication_role = replica;
    DO $$ DECLARE c record; BEGIN
      FOR c IN SELECT table_name, column_name FROM information_schema.columns
        JOIN information_schema.tables USING (table_schema, table_name)
        WHERE table_schema = 'public' AND table_type = 'BASE TABLE' AND data_type = 'uuid'
      LOOP
        EXECUTE format('UPDATE public.%I SET %I = %L WHERE %I = %L',
          c.table_name, c.column_name, '${to}', c.column_name, '${from}');
      END LOOP;
    END $$;
    COMMIT;`)
}

async function register(name: Person): Promise<ApiUser> {
  const api = await Api.create()
  const email = emailOf(name)
  const password = newPassword()
  await api.post("/api/auth/register", {
    displayName: name,
    email,
    password,
    termsAccepted: true,
    privacyPolicyAcknowledged: true,
    bornIn: { month: 6, year: 1995 },
  })
  api.resetCsrf()
  await api.post("/api/auth/email-verification/verify", { code: await verificationCode(email) })
  const me = await api.get<{ userId: string }>("/api/auth/me")
  fixUserId(me.userId, USER_IDS[name])
  const signedIn = await Api.create()
  await signedIn.post("/api/auth/login", { email, password })
  signedIn.resetCsrf()
  return { name, email, password, userId: USER_IDS[name], api: signedIn }
}

/** On Mondays the backend closes the last week within seconds and picks everyone's new quests. */
async function questsPicked(monday: string) {
  for (let attempt = 0; attempt < 60; attempt++) {
    const people = sql(`SELECT count(DISTINCT user_id) FROM quests WHERE week_start = '${monday}'`)
    if (people === String(PEOPLE.length)) return
    await new Promise((resolve) => setTimeout(resolve, 500))
  }
  throw new Error(`The week before ${monday} didn't close`)
}

type Schedule = Record<string, unknown>
type SampleChore = {
  title: string
  category: string
  difficulty: number
  minutes: number
  schedule: Schedule
}

/** Eight chores of different kinds. The orders put the right person's turn on the story's day. */
function sampleChores(id: Record<Person, string>): SampleChore[] {
  const turns = (...order: Person[]) => ({
    assignmentStrategy: "ROUND_ROBIN",
    everyone: true,
    participantUserIds: order.map((name) => id[name]),
  })
  return [
    {
      title: "Wash dishes",
      category: "Kitchen",
      difficulty: 2,
      minutes: 15,
      schedule: {
        recurrenceRule: "FREQ=DAILY",
        dueTime: "21:00",
        ...turns("Leo", "Maya", "Sam"),
      },
    },
    {
      title: "Vacuum",
      category: "Cleaning",
      difficulty: 3,
      minutes: 30,
      schedule: {
        recurrenceRule: "FREQ=WEEKLY;BYDAY=TH",
        dueTime: "18:00",
        ...turns("Leo", "Sam", "Maya"),
      },
    },
    {
      title: "Tidy the kitchen",
      category: "Kitchen",
      difficulty: 2,
      minutes: 20,
      schedule: {
        recurrenceRule: "FREQ=WEEKLY;BYDAY=TH",
        dueTime: "20:00",
        peopleNeeded: 2,
        ...turns("Leo", "Maya", "Sam"),
      },
    },
    {
      title: "Clean bathroom",
      category: "Bathroom",
      difficulty: 4,
      minutes: 40,
      schedule: {
        recurrenceRule: "FREQ=WEEKLY;BYDAY=WE",
        dueTime: "18:00",
        ...turns("Maya", "Leo", "Sam"),
      },
    },
    {
      title: "Garbage bins to the curb",
      category: "Trash",
      difficulty: 1,
      minutes: 5,
      schedule: {
        recurrenceRule: "FREQ=WEEKLY;BYDAY=TU",
        dueTime: "20:00",
        assignmentStrategy: "FIXED",
        fixedAssigneeUserId: id.Leo,
      },
    },
    {
      title: "Laundry",
      category: "Laundry",
      difficulty: 3,
      minutes: 45,
      schedule: {
        recurrenceRule: "FREQ=WEEKLY;BYDAY=SA",
        dueTime: "18:00",
        rotationWeeks: 1,
        ...turns("Sam", "Maya", "Leo"),
      },
    },
    {
      title: "Water plants",
      category: "General",
      difficulty: 1,
      minutes: 5,
      schedule: {
        kind: "AFTER_COMPLETION",
        intervalCount: 3,
        intervalUnit: "DAY",
        dueTime: "19:00",
        ...turns("Sam", "Leo", "Maya"),
      },
    },
    {
      title: "Take out garbage",
      category: "Trash",
      difficulty: 2,
      minutes: 5,
      schedule: {
        kind: "AS_NEEDED",
        backstopEnabled: false,
        ...turns("Leo", "Sam", "Maya"),
      },
    },
  ]
}

async function fill(): Promise<Home> {
  await restartStory()
  saveSnapshot("empty")

  const people = {} as Record<Person, ApiUser>
  for (const name of PEOPLE) people[name] = await register(name)
  const { Maya, Sam, Leo } = people
  const id = { Maya: Maya.userId, Sam: Sam.userId, Leo: Leo.userId }

  const house = await Maya.api.post<{ id: string }>("/api/households", {
    name: "Maple Street",
    timezone: STORY_ZONE,
  })
  const base = `/api/households/${house.id}`
  const link = await Maya.api.get<{ token?: string; url?: string }>(`${base}/invite-link`)
  const token = link.token ?? link.url!.split("/").pop()!
  for (const person of [Sam, Leo]) await person.api.post("/api/household-links/join", { token })
  await Maya.api.put(`${base}/members/${id.Sam}/role`, { role: "ADMIN" })

  const categories = await Maya.api.get<{ id: string; name: string }[]>(`${base}/chore-categories`)
  for (const chore of sampleChores(id)) {
    const category = categories.find((c) => c.name === chore.category)
    if (!category) throw new Error(`The app has no "${chore.category}" category any more`)
    await Maya.api.post(`${base}/chores`, {
      title: chore.title,
      categoryId: category.id,
      defaultPriority: "NORMAL",
      difficulty: chore.difficulty,
      estimatedMinutes: chore.minutes,
      requiresVerification: false,
      schedule: { timezone: STORY_ZONE, startsOn: dayOf(STORY_START), ...chore.schedule },
    })
  }

  const list = async () =>
    (await Maya.api.get<{ lists: { id: string }[] }>(`${base}/board/lists`)).lists[0].id
  const complete = (person: ApiUser, chore: AssignmentDTO) =>
    person.api.post(`${base}/assignments/${chore.id}/complete`)

  /** Everyone does what is theirs by `day`, except the chores in `leave`. */
  const doTheChores = async (day: string, leave: string[] = [], hours: number[] = []) => {
    for (const [index, name] of PEOPLE.entries()) {
      // On the days still on screen, not everyone is done at five o'clock sharp.
      if (hours.length) {
        const midnight = new Date(`${day}T00:00:00-04:00`).getTime()
        await setStoryTime(new Date(midnight + hours[index] * HOUR))
      }
      const person = people[name]
      const mine = await person.api.get<AssignmentDTO[]>(`${base}/my-chores?status=UPCOMING`)
      for (const chore of mine) {
        if (chore.scheduledFor > day || chore.kind === "AS_NEEDED") continue
        if (leave.includes(chore.title) || !chore.canComplete) continue
        await complete(person, chore)
      }
    }
  }

  /** Whoever's turn it is takes the garbage out: a chore for when the bin is full. */
  const takeOutGarbage = async () => {
    const { householdJobs = [] } = await Maya.api.get<{ householdJobs?: AssignmentDTO[] }>(
      `${base}/dashboard`,
    )
    const job = householdJobs.find((chore) => chore.title === "Take out garbage")
    const turn = PEOPLE.find((name) => id[name] === job?.turn?.userId)
    if (!job || !turn) throw new Error("Nobody's turn to take out the garbage")
    await complete(people[turn], job)
  }

  // Four full weeks, then Monday to Wednesday of the story's week.
  for (let day = 0; day < LAST_DAY; day++) {
    const now = at(day, 17)
    await setStoryTime(now)
    // Quests depend on what is done when the last week closes: let that happen first.
    if (day > 0 && day % 7 === 0) await questsPicked(dayOf(now))
    // Yesterday's bathroom turn is the home's one overdue chore.
    const recent = day >= LAST_DAY - 3
    // Everything up to the last evening has been read.
    if (day === LAST_DAY - 1) {
      for (const name of PEOPLE) await people[name].api.call("PATCH", "/api/notifications/read-all")
    }
    await doTheChores(
      dayOf(now),
      day === LAST_DAY - 1 ? ["Clean bathroom"] : [],
      recent ? [17.2 + (day % 3) * 0.3, 17.9, 18.3 + (day % 2) * 0.4] : [],
    )
    if (day % 4 === 2) await takeOutGarbage()
  }

  // The evening before and the morning of the story's day: the Board, and a few notifications.
  await setStoryTime(at(LAST_DAY - 1, 19))
  const post = (person: ApiUser, data: Record<string, unknown>) =>
    person.api.post<{ id: string }>(`${base}/board/posts`, data)
  const shopping = await list()
  const buy = (person: ApiUser, name: string, note: string | null = null) =>
    person.api.post<{ item: { id: string } }>(`${base}/board/lists/${shopping}/items`, {
      name,
      note,
    })
  await post(Maya, {
    type: "EVENT",
    title: "House dinner",
    details: "Pasta night. Bring something for dessert.",
    eventDate: dayOf(at(LAST_DAY + 2, 18)),
    startTime: "18:30",
  })
  await buy(Maya, "Milk", "2 L")
  await buy(Leo, "Dish soap")
  await setStoryTime(at(LAST_DAY, 8))
  await takeOutGarbage()
  const eggs = await buy(Sam, "Eggs")
  await Sam.api.post(`${base}/board/list-items/${eggs.item.id}/claim`)
  await buy(Leo, "Coffee")
  await post(Sam, {
    type: "HEADS_UP",
    title: "Plumber comes on Friday",
    details: "Between 9 and 11 in the morning. I'll be home to let them in.",
  })

  await setStoryTime(new Date(STORY_NOW.getTime() - 10 * 60 * 1000))
  for (const name of PEOPLE) {
    // The one-time welcome story, last week's recap and the medal pop-ups are behind them.
    const { api } = people[name]
    await api.post(`${base}/progress/welcome/seen`, { keys: [], week: null })
    const { recap } = await api.get<{ recap: { weekStart: string } | null }>(
      `${base}/progress/recap`,
    )
    if (recap) await api.post(`${base}/progress/recap/seen`, { week: recap.weekStart })
    for (let round = 0; round < 5; round++) {
      const { moments } = await api.get<{ moments: { key: string }[] }>(`${base}/progress/moments`)
      if (!moments.length) break
      await api.post(`${base}/progress/moments/ack`, { keys: moments.map((m) => m.key) })
    }
  }

  const resident = async (person: ApiUser): Promise<Resident> => ({
    userId: person.userId,
    password: person.password,
    session: await person.api.context.storageState(),
  })
  const home: Home = {
    householdId: house.id,
    inviteToken: token,
    people: { Maya: await resident(Maya), Sam: await resident(Sam), Leo: await resident(Leo) },
  }
  // How many reminders have come by now depends on how fast this ran. Let the last ones arrive (the
  // scheduler looks every two seconds) and read them: the bell counts what housemates did.
  await new Promise((resolve) => setTimeout(resolve, 6_000))
  for (const name of PEOPLE) {
    const { api } = people[name]
    const { items } = await api.get<{
      items: { id: string; category: string; readAt: string | null }[]
    }>("/api/notifications/page")
    for (const { id, category, readAt } of items) {
      if (category === "CHORE_REMINDER" && !readAt) {
        await api.call("PATCH", `/api/notifications/${id}/read`)
      }
    }
  }
  saveSnapshot("filled")
  writeFileSync(HOME_FILE, JSON.stringify(home), { mode: 0o600 })
  return home
}

/** The sample home: filled once per stack (about two minutes), then only put back. */
export async function sampleHome(): Promise<Home> {
  const filled = sql("SELECT count(*) FROM pg_namespace WHERE nspname = 'filled'") === "1"
  if (filled && existsSync(HOME_FILE)) return JSON.parse(readFileSync(HOME_FILE, "utf8")) as Home
  if (sql("SELECT count(*) FROM pg_namespace WHERE nspname = 'empty'") === "1") {
    await restoreSnapshot("empty")
  }
  return fill()
}
