import { api } from "@/lib/auth/api"
import type { IntervalUnit, ScheduleKind } from "@/lib/household/chores"

/** The six kinds of thing Activity can be filtered by, in the filter's order. */
export const ACTIVITY_CATEGORIES = [
  "DONE",
  "SCHEDULE",
  "WHO",
  "CHORE_SETUP",
  "BOARD",
  "HOUSEHOLD",
] as const
export type ActivityCategory = (typeof ACTIVITY_CATEGORIES)[number]

/** {@link userId} is null for a deleted account, whose name is "Former member". */
/** `key` says whether two people of a page are the same one, deleted accounts included. */
export type ActivityPerson = { userId: string | null; name: string; key: string }

/** One changed field: two texts, two lists of people, or (hidden) only that it changed. */
export type ActivityChange = {
  field: string
  from: string | null
  to: string | null
  people: boolean
  fromPeople: ActivityPerson[]
  toPeople: ActivityPerson[]
  hidden: boolean
}

export type ActivityEvent = {
  id: string
  /** The server may know types this app doesn't yet. */
  type: string
  category: ActivityCategory | null
  occurredAt: string
  /** Null: DirtyDuty did it by itself. */
  actor: ActivityPerson | null
  /** Null when it isn't about a chore. */
  choreId: string | null
  title: string | null
  subject: ActivityPerson | null
  day: string | null
  dueAt: string | null
  assignees: ActivityPerson[]
  creditedTo: ActivityPerson[]
  coveredFor: ActivityPerson | null
  turns: number | null
  lastDay: string | null
  reason: string | null
  /** What made DirtyDuty do it: the event in which someone went away, came back, joined or left. */
  cause: {
    type: string
    person: ActivityPerson | null
    awayUntil: string | null
    /** As on the event. */
    untilBack?: boolean | null
  } | null
  requestType: string | null
  requestedBy: ActivityPerson | null
  asked: ActivityPerson | null
  swapTitle: string | null
  swapDay: string | null
  listTitle: string | null
  postType: string | null
  allFuture: boolean
  awayNotice: boolean
  backfilled: boolean
  /** Changed away dates: whether "Until I'm back" is on. Missing in entries from before it was kept. */
  untilBack?: boolean | null
  changes: ActivityChange[]
}

/** One event, or several the same person did in one action, newest first. */
export type ActivityRow = { id: string; events: ActivityEvent[] }

export type ActivityChore = {
  id: string
  title: string
  archived: boolean
  kind: ScheduleKind | null
  recurrenceRule: string | null
  startsOn: string | null
  endsOn: string | null
  intervalCount: number | null
  intervalUnit: IntervalUnit | null
  backstopDays: number | null
}

export type ActivityPage = {
  rows: ActivityRow[]
  nextCursor: string | null
  /** The chore a history is about, on its first page. */
  chore: ActivityChore | null
}

/** Someone Activity can be filtered by; {@link key} is what the server filters on. */
export type ActivityPersonChoice = {
  key: string
  userId: string | null
  name: string
  role: string | null
  kind: "MEMBER" | "LEFT" | "FORMER_MEMBERS" | "DIRTYDUTY"
}

/** What the list is narrowed to. Days are "YYYY-MM-DD" in the household's time zone. */
export type ActivityQuery = {
  search: string
  people: string[]
  categories: ActivityCategory[]
  from: string | null
  to: string | null
}

const household = (householdId: string) => `/api/households/${encodeURIComponent(householdId)}`

function withParams(path: string, params: URLSearchParams) {
  const query = params.toString()
  return query ? `${path}?${query}` : path
}

export const activityApi = {
  page: (householdId: string, query: ActivityQuery, cursor?: string) => {
    const params = new URLSearchParams()
    if (query.search) params.set("search", query.search)
    query.people.forEach((key) => params.append("person", key))
    query.categories.forEach((category) => params.append("category", category))
    if (query.from) params.set("from", query.from)
    if (query.to) params.set("to", query.to)
    if (cursor) params.set("cursor", cursor)
    return api.get<ActivityPage>(withParams(`${household(householdId)}/activity`, params))
  },
  latest: (householdId: string) =>
    api.get<ActivityPage>(`${household(householdId)}/activity/latest`),
  people: (householdId: string) =>
    api.get<{ people: ActivityPersonChoice[] }>(`${household(householdId)}/activity/people`),
  choreHistory: (householdId: string, choreId: string, cursor?: string) => {
    const params = new URLSearchParams()
    if (cursor) params.set("cursor", cursor)
    return api.get<ActivityPage>(
      withParams(`${household(householdId)}/chores/${encodeURIComponent(choreId)}/history`, params),
    )
  },
}
