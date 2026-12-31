import type { CategoryIconName } from "@/components/chore-sync/category-icon"
import { formatClockTime, formatShortDate, formatWeekdayDate } from "@/lib/datetime"
import type { ActivityCategory, ActivityEvent, ActivityPerson, ActivityRow } from "./api"
import { dayRange, describeChanges, find, POST_TYPES, repeatChange } from "./fields"

/** Every type the server records. The test compares this with the server's own list. */
export const ACTIVITY_TYPES = [
  "CHORE_COMPLETED",
  "CHORE_UNDONE",
  "TURN_MOVED",
  "TURN_SKIPPED",
  "TURN_UNSKIPPED",
  "CHORE_NEEDS_DOING",
  "AWAY_SET",
  "AWAY_CHANGED",
  "AWAY_ENDED",
  "AWAY_CANCELLED",
  "TURN_REASSIGNED",
  "REQUEST_SENT",
  "REQUEST_ACCEPTED",
  "REQUEST_DECLINED",
  "REQUEST_CANCELLED",
  "REQUEST_CLOSED",
  "CHORE_CREATED",
  "CHORE_EDITED",
  "CHORE_PAUSED",
  "CHORE_ACTIVATED",
  "CHORE_ARCHIVED",
  "CATEGORY_CREATED",
  "CATEGORY_EDITED",
  "CATEGORY_DELETED",
  "POST_CREATED",
  "POST_EDITED",
  "POST_DELETED",
  "POST_HANDLED",
  "POST_RELEASED",
  "POST_FIXED",
  "LIST_CREATED",
  "LIST_RENAMED",
  "LIST_ARCHIVED",
  "ITEM_ADDED",
  "ITEM_EDITED",
  "ITEM_REMOVED",
  "ITEM_CLAIMED",
  "ITEM_RELEASED",
  "ITEM_BOUGHT",
  "ITEM_UNBOUGHT",
  "ITEM_NEEDED_TODAY",
  "HOUSEHOLD_CREATED",
  "HOUSEHOLD_SETTINGS_CHANGED",
  "INVITE_LINK_RESET",
  "MEMBER_JOINED",
  "MEMBER_REJOINED",
  "MEMBER_LEFT",
  "MEMBER_REMOVED",
  "MEMBER_PROMOTED",
  "MEMBER_DEMOTED",
  "OWNERSHIP_TRANSFERRED",
] as const
export type ActivityType = (typeof ACTIVITY_TYPES)[number]

export const CATEGORY_WORDS: Record<
  ActivityCategory,
  { icon: CategoryIconName; name: string; hint: string }
> = {
  DONE: { icon: "done", name: "Done", hint: "Completed, undone" },
  SCHEDULE: { icon: "schedule", name: "Schedule", hint: "Moved, skipped, away" },
  WHO: { icon: "who", name: "Who", hint: "Reassigned, requests" },
  CHORE_SETUP: { icon: "setup", name: "Chore setup", hint: "Created, edited, paused, archived" },
  BOARD: { icon: "board", name: "Board", hint: "Posts, lists, bought items" },
  HOUSEHOLD: { icon: "household", name: "Household", hint: "Members, roles, settings" },
}

/** A piece of a sentence; people and things are strong. */
export type Part = { text: string; strong?: boolean }
export type FromTo = { from: string; to: string }

export type Wording = {
  icon: CategoryIconName
  sentence: Part[]
  /** The line under it: words, or a value before and after. */
  detail?: string | null
  change?: FromTo | null
}

/** In a chore's own history the chore is "it"; anywhere else it's named. */
export type Scope = "household" | "chore"

type Context = { event: ActivityEvent; timeZone: string; scope: Scope }
type Entry = {
  icon: CategoryIconName
  one: (context: Context) => Omit<Wording, "icon"> & { icon?: CategoryIconName }
  /** Several at once: "completed" "chores" reads "Farhan completed 3 chores". */
  many: [verb: string, things: string, after?: string]
}

const DIRTYDUTY = "DirtyDuty"
const b = (text: string): Part => ({ text, strong: true })

/** Joins text and strong parts into one sentence. */
function say(...parts: (string | Part)[]): Part[] {
  return parts.map((part) => (typeof part === "string" ? { text: part } : part))
}

export function sentenceText(sentence: Part[]) {
  return sentence.map((part) => part.text).join("")
}

/** "Farhan", "Farhan and Nadia", "Farhan, Salman and Nadia", "Farhan, Salman and 2 more". */
export function joinNames(people: ActivityPerson[]) {
  const names = people.map((person) => person.name)
  const [first, second, third] = names
  if (names.length <= 2) return names.join(" and ") || "Nobody"
  if (names.length === 3 && names.join("").length <= 30) return `${first}, ${second} and ${third}`
  // Long names would fill the card: the rest are counted.
  return names.length > 3 && first.length + second.length <= 30
    ? `${first}, ${second} and ${names.length - 2} more`
    : `${first} and ${names.length - 1} more`
}

const actor = (event: ActivityEvent) => b(event.actor?.name ?? DIRTYDUTY)
const thing = (event: ActivityEvent) => b(event.title ?? "something")
const chore = ({ event, scope }: Context, inHistory: "it" | "this chore" = "it"): Part =>
  scope === "chore" ? { text: inHistory } : b(event.title ?? "a chore")
const samePerson = (one: ActivityPerson | null, other: ActivityPerson | null) =>
  Boolean(one?.key && one.key === other?.key)

function peopleChange(event: ActivityEvent): FromTo | null {
  const people = find(event, "people")
  return people ? { from: joinNames(people.fromPeople), to: joinNames(people.toPeople) } : null
}

const forDay = (event: ActivityEvent) => (event.day ? `For ${formatWeekdayDate(event.day)}` : null)

/** "12 turns of " when an automatic change covers several turns of the chore. */
const turnsOf = (event: ActivityEvent) =>
  event.turns && event.turns > 1 ? `${event.turns} turns of ` : ""

/**
 * Why DirtyDuty did it: "Salman is away", "Salman is back", "Nadia joined", "Salman left". Null
 * when it isn't known.
 */
export function automaticReason(event: ActivityEvent): string | null {
  if (event.actor) return null
  const { cause } = event
  const people = find(event, "people")
  const released = find(event, "handler") ?? find(event, "claimedBy")
  const reason =
    event.reason ??
    (cause?.type === "MEMBER_LEFT" || cause?.type === "MEMBER_REMOVED" ? "MEMBER_LEFT" : null)
  const name = cause?.person?.name
  switch (reason) {
    case "AWAY": {
      if (cause?.type === "AWAY_ENDED" || cause?.type === "AWAY_CANCELLED") {
        return `${name ?? "Someone"} is back`
      }
      // New dates can free a day as well as take one.
      const gaveBack =
        event.type === "TURN_UNSKIPPED" ||
        people?.toPeople.some((person) => samePerson(person, cause?.person ?? null))
      if (gaveBack) return name ? `${name}’s away dates changed` : "Away dates changed"
      const away = name ?? event.coveredFor?.name
      return away ? `${away} is away` : "Someone is away"
    }
    case "MEMBER_JOINED":
      return `${name ?? "someone"} joined`
    case "CLOSED_AT_EXIT":
    case "MEMBER_LEFT": {
      const left = name ?? released?.fromPeople[0]?.name ?? "someone"
      return cause?.type === "MEMBER_REMOVED" ? `${left} was removed` : `${left} left`
    }
    default:
      return null
  }
}

function automatic(event: ActivityEvent) {
  if (event.actor) return null
  const reason = automaticReason(event)
  if (!reason) return "Automatic"
  // Mid-sentence, only a name keeps its capital.
  const words = reason
    .replace(/^Someone is/, "someone is")
    .replace(/^Away dates changed/, "away dates changed")
  return `Automatic, because ${words}`
}

function duration(milliseconds: number) {
  const minutes = Math.max(1, Math.floor(milliseconds / 60_000))
  const [count, unit] =
    minutes < 60
      ? [minutes, "minute"]
      : minutes < 1440
        ? [Math.floor(minutes / 60), "hour"]
        : [Math.floor(minutes / 1440), "day"]
  return `${count} ${unit}${count === 1 ? "" : "s"}`
}

/** Whether it was done by its deadline. Null without one, and for what was saved before Activity. */
function lateness(event: ActivityEvent, forSomeone: boolean) {
  if (!event.dueAt || event.backfilled) return null
  const late = Date.parse(event.occurredAt) - Date.parse(event.dueAt)
  if (Number.isNaN(late)) return null
  if (late <= 0) return "On time"
  return forSomeone ? `${duration(late)} after it was due` : `${duration(late)} late`
}

/** Whose turn someone else did: nobody when it was theirs too, or nobody's. */
export function helpedPeople(event: ActivityEvent) {
  const doers = [event.actor, ...event.creditedTo]
  return event.assignees.some((person) => doers.some((doer) => samePerson(doer, person)))
    ? []
    : event.assignees
}

/** Whoever did it first, then the others it was shared with. */
export function doneBy(event: ActivityEvent): ActivityPerson[] {
  const others = event.creditedTo.filter((person) => !samePerson(person, event.actor))
  return event.actor ? [event.actor, ...others] : others
}

/** Its day before and after, or its time when the day stayed. */
function moveChange(event: ActivityEvent, timeZone: string): FromTo | null {
  const day = find(event, "day")
  if (day?.from && day.to)
    return { from: formatWeekdayDate(day.from), to: formatWeekdayDate(day.to) }
  const due = find(event, "dueAt")
  if (!due) return null
  const clock = (at: string | null) => (at ? formatClockTime(at, timeZone) : "No time")
  return { from: clock(due.from), to: clock(due.to) }
}

/** One change shows itself; more are counted. */
function editSummary(event: ActivityEvent): Pick<Wording, "detail" | "change"> {
  const changes = describeChanges(event)
  if (changes.length === 0) return {}
  if (changes.length > 1) return { detail: `${changes.length} changes` }
  const [{ label, from, to, text }] = changes
  return text ? { detail: `${label} changed` } : { change: { from: from ?? "", to: to ?? "" } }
}

/** The new name is all that changed. */
function renamed(event: ActivityEvent, field = "title"): FromTo | null {
  const title = find(event, field)
  return title?.from && title.to && describeChanges(event).length === 1
    ? { from: title.from, to: title.to }
    : null
}

const DAY_MS = 86_400_000

/**
 * Whether a last day away may be the internal limit of "Until I'm back" (90 days) instead of a day
 * someone chose. Only for older entries: an edit that left "Until I'm back" as it was didn't say
 * whether it was on, so a day this far ahead isn't shown for one.
 */
export const mayBeAwayLimit = (day: string | null | undefined, occurredAt: string) =>
  day != null && Date.parse(day) - Date.parse(occurredAt) > 60 * DAY_MS

/** The last day away; none for "Until I'm back", which stores only the longest it can last. */
function awayEnd(event: ActivityEvent, side: "from" | "to") {
  const untilBack = find(event, "untilBack")
  const ends = find(event, "endsOn")
  if (untilBack) return untilBack[side] === "true" ? null : ends?.[side]
  if (event.type === "AWAY_CHANGED" && event.untilBack != null) {
    return event.untilBack ? null : ends?.[side]
  }
  // Unchanged, so it's the same on both sides: a new last day that may be the limit hides both, and
  // one too near to be it shows that the old one was a day they chose.
  const mayBeLimit = mayBeAwayLimit(ends?.to, event.occurredAt)
  return event.type === "AWAY_CHANGED" && mayBeLimit ? null : ends?.[side]
}

export const awayDays = (event: ActivityEvent, side: "from" | "to") =>
  dayRange(find(event, "startsOn")?.[side], awayEnd(event, side))

function awayChange(event: ActivityEvent): Pick<Wording, "detail" | "change"> {
  const starts = find(event, "startsOn")
  const ends = find(event, "endsOn")
  const untilBack = find(event, "untilBack")
  const until = (day: string | null | undefined) =>
    day ? `Until ${formatShortDate(day)}` : "Until they’re back"
  if (starts && (ends || untilBack)) {
    return { change: { from: awayDays(event, "from") ?? "", to: awayDays(event, "to") ?? "" } }
  }
  if (starts?.from && starts.to) {
    return {
      change: {
        from: `From ${formatShortDate(starts.from)}`,
        to: `From ${formatShortDate(starts.to)}`,
      },
    }
  }
  if (ends && !untilBack && !awayEnd(event, "to")) return {}
  if (ends) {
    return { change: { from: until(awayEnd(event, "from")), to: until(awayEnd(event, "to")) } }
  }
  return {}
}

/** " for Salman" when an owner or admin did it for someone else. */
const onBehalf = (event: ActivityEvent) =>
  event.subject && !samePerson(event.subject, event.actor) ? [" for ", b(event.subject.name)] : []

const listOf = (event: ActivityEvent) => event.listTitle

function createdDetail(event: ActivityEvent) {
  const repeats = repeatChange(event, "to")
  const starts = find(event, "startsOn")?.to
  if (!repeats) return null
  if (!starts) return repeats
  const day = formatShortDate(starts)
  const once = find(event, "repeat")?.to === "FREQ=ONCE"
  return once ? `${repeats}, on ${day}` : `${repeats}, starting ${day}`
}

/** A plain "Farhan did X to Y" about something with a title. */
const simple =
  (verb: string, detail?: (event: ActivityEvent) => string | null, after = ""): Entry["one"] =>
  ({ event }) => ({
    sentence: say(actor(event), ` ${verb} `, thing(event), ...(after ? [after] : [])),
    detail: detail?.(event),
  })

const setup =
  (verb: string): Entry["one"] =>
  (context) => ({
    sentence: say(actor(context.event), ` ${verb} `, chore(context, "this chore")),
  })

const member =
  (verb: string, detail?: string): Entry["one"] =>
  ({ event }) => ({
    sentence: say(b((event.subject ?? event.actor)?.name ?? "Someone"), ` ${verb} the household`),
    detail,
  })

const role =
  (article: string): Entry["one"] =>
  ({ event }) => {
    const change = find(event, "role") && editSummary(event).change
    const who = b(event.subject?.name ?? "someone")
    return change
      ? { sentence: say(actor(event), " changed ", who, "’s role"), change }
      : { sentence: say(actor(event), " made ", who, ` ${article}`) }
  }

/** What each type says. A type without an entry here doesn't compile, nor pass the test. */
export const WORDING: Record<ActivityType, Entry> = {
  CHORE_COMPLETED: {
    icon: "done",
    one: (context) => {
      const { event } = context
      const helped = helpedPeople(event)
      return {
        sentence: say(
          b(joinNames(doneBy(event))),
          " completed ",
          chore(context),
          ...(helped.length > 0 ? [" for ", b(joinNames(helped))] : []),
        ),
        detail: lateness(event, helped.length > 0),
      }
    },
    many: ["completed", "chores"],
  },
  CHORE_UNDONE: {
    icon: "undone",
    one: (context) => ({
      sentence: say(actor(context.event), " undid ", chore(context)),
      change: { from: "Done", to: "Not done" },
    }),
    many: ["undid", "chores"],
  },
  TURN_MOVED: {
    icon: "schedule",
    one: (context) => {
      const { event, timeZone } = context
      const sentence = say(actor(event), " moved ", turnsOf(event), chore(context))
      return event.actor
        ? { sentence, change: moveChange(event, timeZone) }
        : { sentence, detail: automatic(event) }
    },
    many: ["moved", "chores"],
  },
  TURN_SKIPPED: {
    icon: "schedule",
    one: (context) => {
      const { event } = context
      if (event.actor) {
        return { sentence: say(actor(event), " skipped ", chore(context)), detail: forDay(event) }
      }
      const reason = automaticReason(event)
      if (event.reason === "CLOSED_AT_EXIT") {
        return {
          sentence: say(actor(event), " closed ", turnsOf(event), chore(context)),
          detail: `Not done, because ${reason?.replace(/^Someone/, "someone")}`,
        }
      }
      return {
        sentence: say(actor(event), " paused ", turnsOf(event), chore(context)),
        detail: reason?.endsWith(" is away")
          ? `While ${reason.replace(/^Someone/, "someone")}`
          : (reason ?? forDay(event)),
      }
    },
    many: ["skipped", "chores"],
  },
  TURN_UNSKIPPED: {
    icon: "schedule",
    one: (context) => {
      const { event } = context
      return {
        sentence: say(actor(event), " brought back ", turnsOf(event), chore(context)),
        detail: automaticReason(event) ?? forDay(event),
      }
    },
    many: ["brought back", "chores"],
  },
  CHORE_NEEDS_DOING: {
    icon: "schedule",
    one: (context) => ({
      sentence: say(actor(context.event), " said ", chore(context), " needs doing"),
    }),
    many: ["said", "chores", " need doing"],
  },
  AWAY_SET: {
    icon: "schedule",
    one: ({ event }) => ({
      sentence: say(actor(event), " turned on away mode", ...onBehalf(event)),
      detail: awayDays(event, "to"),
    }),
    many: ["turned on away mode for", "people"],
  },
  AWAY_CHANGED: {
    icon: "schedule",
    one: ({ event }) => ({
      sentence: say(actor(event), " changed the away dates", ...onBehalf(event)),
      ...awayChange(event),
    }),
    many: ["changed the away dates for", "people"],
  },
  AWAY_ENDED: {
    icon: "schedule",
    one: ({ event }) => ({
      sentence: event.actor
        ? say(actor(event), " ended away mode early", ...onBehalf(event))
        : say(b(event.subject?.name ?? "Someone"), "’s away mode ended"),
    }),
    many: ["ended away mode for", "people"],
  },
  AWAY_CANCELLED: {
    icon: "removed",
    one: ({ event }) => ({
      sentence: say(actor(event), " cancelled away mode", ...onBehalf(event)),
      detail: awayDays(event, "from"),
    }),
    many: ["cancelled away mode for", "people"],
  },
  TURN_REASSIGNED: {
    icon: "who",
    one: (context) => {
      const { event } = context
      if (event.actor) {
        return {
          sentence: say(actor(event), " reassigned ", chore(context)),
          change: peopleChange(event),
        }
      }
      const to = find(event, "people")?.toPeople ?? []
      return {
        sentence:
          to.length > 0
            ? say(actor(event), " gave ", turnsOf(event), chore(context), " to ", b(joinNames(to)))
            : say(actor(event), " released ", turnsOf(event), chore(context)),
        detail: automatic(event),
      }
    },
    many: ["reassigned", "chores"],
  },
  REQUEST_SENT: {
    icon: "who",
    one: (context) => {
      const { event } = context
      const asked = event.asked ? b(event.asked.name) : "everyone"
      return event.requestType === "SWAP"
        ? {
            sentence: say(
              actor(event),
              " asked ",
              asked,
              " to swap ",
              chore(context),
              " for ",
              b(event.swapTitle ?? "another chore"),
            ),
          }
        : {
            sentence: say(actor(event), " asked ", asked, " to take ", chore(context)),
            detail: forDay(event),
          }
    },
    many: ["sent requests for", "chores"],
  },
  REQUEST_ACCEPTED: {
    icon: "who",
    one: (context) => {
      const { event, scope } = context
      return {
        sentence: say(
          actor(event),
          " accepted ",
          chore(context),
          ...(scope === "chore" && event.requestedBy ? [" from ", b(event.requestedBy.name)] : []),
        ),
        change: peopleChange(event),
      }
    },
    many: ["accepted", "chores"],
  },
  REQUEST_DECLINED: {
    icon: "who",
    one: (context) => {
      const { event } = context
      const keeps = event.requestedBy ? [event.requestedBy] : event.assignees
      return {
        sentence: say(actor(event), " declined ", chore(context)),
        detail: keeps.length > 0 ? `Stays with ${joinNames(keeps)}` : null,
      }
    },
    many: ["declined", "chores"],
  },
  REQUEST_CANCELLED: {
    icon: "removed",
    one: (context) => {
      const { event } = context
      return event.actor
        ? { sentence: say(actor(event), " cancelled the request for ", chore(context)) }
        : { ...closedRequest(context, "cancelled"), icon: "who", detail: automatic(event) }
    },
    many: ["cancelled requests for", "chores"],
  },
  REQUEST_CLOSED: {
    icon: "who",
    one: (context) => ({
      ...closedRequest(context, "closed"),
      detail: closedReason(context.event),
    }),
    many: ["closed requests for", "chores"],
  },
  CHORE_CREATED: {
    icon: "setup",
    one: (context) => ({
      ...setup("created")(context),
      detail: createdDetail(context.event),
    }),
    many: ["created", "chores"],
  },
  CHORE_EDITED: {
    icon: "setup",
    one: (context) => {
      const { event, scope } = context
      const names = renamed(event)
      return names
        ? {
            sentence: say(
              actor(event),
              " renamed ",
              scope === "chore" ? "this chore" : b(names.from),
            ),
            change: names,
          }
        : { ...setup("edited")(context), ...editSummary(event) }
    },
    many: ["edited", "chores"],
  },
  CHORE_PAUSED: {
    icon: "setup",
    one: (context) => ({
      ...setup("paused")(context),
      detail: context.event.actor ? null : "Nobody is left to do it",
    }),
    many: ["paused", "chores"],
  },
  CHORE_ACTIVATED: {
    icon: "setup",
    one: (context) => ({
      sentence: say(actor(context.event), " turned ", chore(context, "this chore"), " back on"),
    }),
    many: ["turned", "chores", " back on"],
  },
  CHORE_ARCHIVED: { icon: "removed", one: setup("archived"), many: ["archived", "chores"] },
  CATEGORY_CREATED: {
    icon: "setup",
    one: simple("created the category"),
    many: ["created", "categories"],
  },
  CATEGORY_EDITED: {
    icon: "setup",
    one: ({ event }) => {
      const names = renamed(event)
      return names
        ? { sentence: say(actor(event), " renamed a category"), change: names }
        : {
            sentence: say(actor(event), " edited the category ", thing(event)),
            ...editSummary(event),
          }
    },
    many: ["edited", "categories"],
  },
  CATEGORY_DELETED: {
    icon: "removed",
    one: simple("deleted the category"),
    many: ["deleted", "categories"],
  },
  POST_CREATED: {
    icon: "board",
    one: (context) =>
      context.event.awayNotice
        ? { sentence: say(actor(context.event), " posted an away heads-up") }
        : simple("posted", (event) => POST_TYPES[event.postType ?? ""] ?? null)(context),
    many: ["posted", "posts"],
  },
  POST_EDITED: {
    icon: "board",
    one: ({ event }) => {
      if (event.awayNotice) return { sentence: say(actor(event), " edited the away heads-up") }
      const repeat = find(event, "repeat")
      if (event.allFuture && repeat && repeat.to === null && event.changes.length === 1) {
        return { sentence: say(actor(event), " stopped repeating ", thing(event)) }
      }
      return { sentence: say(actor(event), " edited ", thing(event)), ...editSummary(event) }
    },
    many: ["edited", "posts"],
  },
  POST_DELETED: {
    icon: "removed",
    one: (context) =>
      context.event.awayNotice
        ? { sentence: say(actor(context.event), " deleted the away heads-up") }
        : simple("deleted the post", (event) => (event.allFuture ? "This and later dates" : null))(
            context,
          ),
    many: ["deleted", "posts"],
  },
  POST_HANDLED: { icon: "board", one: simple("is handling"), many: ["is handling", "posts"] },
  POST_RELEASED: {
    icon: "board",
    one: ({ event }) =>
      event.actor
        ? { sentence: say(actor(event), " stopped handling ", thing(event)) }
        : { sentence: say(actor(event), " released ", thing(event)), detail: automatic(event) },
    many: ["released", "posts"],
  },
  POST_FIXED: { icon: "board", one: simple("fixed"), many: ["fixed", "problems"] },
  LIST_CREATED: { icon: "board", one: simple("created the list"), many: ["created", "lists"] },
  LIST_RENAMED: {
    icon: "board",
    one: ({ event }) => ({
      sentence: say(actor(event), " renamed a list"),
      change: renamed(event),
    }),
    many: ["renamed", "lists"],
  },
  LIST_ARCHIVED: { icon: "removed", one: simple("removed the list"), many: ["removed", "lists"] },
  ITEM_ADDED: { icon: "board", one: simple("added", listOf), many: ["added", "items"] },
  ITEM_EDITED: {
    icon: "board",
    one: ({ event }) => {
      const names = renamed(event)
      return names
        ? { sentence: say(actor(event), " changed an item"), change: names }
        : { sentence: say(actor(event), " changed ", thing(event)), ...editSummary(event) }
    },
    many: ["changed", "items"],
  },
  ITEM_REMOVED: { icon: "removed", one: simple("removed", listOf), many: ["removed", "items"] },
  ITEM_CLAIMED: { icon: "board", one: simple("will get", listOf), many: ["will get", "items"] },
  ITEM_RELEASED: {
    icon: "board",
    one: (context) =>
      context.event.actor
        ? simple("won’t get", listOf, " after all")(context)
        : simple("released", automatic)(context),
    many: ["released", "items"],
  },
  ITEM_BOUGHT: { icon: "board", one: simple("bought", listOf), many: ["bought", "items"] },
  ITEM_UNBOUGHT: {
    icon: "undone",
    one: ({ event }) => ({
      sentence: say(actor(event), " put ", thing(event), " back on the list"),
      change: { from: "Bought", to: "To buy" },
    }),
    many: ["put", "items", " back on the list"],
  },
  ITEM_NEEDED_TODAY: {
    icon: "board",
    one: (context) =>
      simple(
        find(context.event, "neededToday")?.to === "false" ? "no longer needs" : "needs",
        listOf,
        " today",
      )(context),
    many: ["changed", "items"],
  },
  HOUSEHOLD_CREATED: {
    icon: "household",
    one: ({ event }) => ({ sentence: say(actor(event), " created the household") }),
    many: ["created", "households"],
  },
  HOUSEHOLD_SETTINGS_CHANGED: {
    icon: "household",
    one: ({ event }) => {
      const names = renamed(event, "name")
      if (names) return { sentence: say(actor(event), " renamed the household"), change: names }
      if (find(event, "reminders")) {
        return { sentence: say(actor(event), " changed the reminder settings") }
      }
      const shame = find(event, "wallOfShame")
      if (shame) {
        return {
          sentence: say(
            actor(event),
            ` turned ${shame.to === "true" ? "on" : "off"} the Wall of Shame`,
          ),
          ...editSummary(event),
        }
      }
      return {
        sentence: say(actor(event), " edited the household details"),
        ...editSummary(event),
      }
    },
    many: ["changed", "household settings"],
  },
  INVITE_LINK_RESET: {
    icon: "household",
    one: ({ event }) => ({
      sentence: say(actor(event), " reset the invite link"),
      detail: "The old link stopped working",
    }),
    many: ["reset", "invite links"],
  },
  MEMBER_JOINED: {
    icon: "household",
    one: member("joined", "As a member"),
    many: ["added", "people"],
  },
  MEMBER_REJOINED: {
    icon: "household",
    one: member("rejoined", "As a member"),
    many: ["added", "people"],
  },
  MEMBER_LEFT: { icon: "removed", one: member("left"), many: ["removed", "people"] },
  MEMBER_REMOVED: {
    icon: "removed",
    one: ({ event }) => ({
      sentence: say(actor(event), " removed ", b(event.subject?.name ?? "someone")),
    }),
    many: ["removed", "people"],
  },
  MEMBER_PROMOTED: {
    icon: "household",
    one: role("an admin"),
    many: ["changed the role of", "people"],
  },
  MEMBER_DEMOTED: {
    icon: "household",
    one: role("a member"),
    many: ["changed the role of", "people"],
  },
  OWNERSHIP_TRANSFERRED: {
    icon: "household",
    one: ({ event }) => ({
      sentence: say(actor(event), " made ", b(event.subject?.name ?? "someone"), " the owner"),
      change:
        event.actor && event.subject ? { from: event.actor.name, to: event.subject.name } : null,
    }),
    many: ["changed the owner for", "households"],
  },
}

function closedRequest(context: Context, verb: string) {
  const { event } = context
  const whose = event.requestedBy ? [b(event.requestedBy.name), "’s request"] : ["a request"]
  return { sentence: say(actor(event), ` ${verb} `, ...whose, " for ", chore(context)) }
}

export function closedReason(event: ActivityEvent) {
  if (event.reason === "EXPIRED") return "Nobody took it in time"
  if (event.reason === "TURN_CHANGED") return "The chore changed"
  return automatic(event)
}

function entryFor(event: ActivityEvent): Entry | undefined {
  return Object.hasOwn(WORDING, event.type) ? WORDING[event.type as ActivityType] : undefined
}

/** One event in words. A type this version doesn't know still says who changed something. */
export function eventWording(event: ActivityEvent, timeZone: string, scope: Scope): Wording {
  const entry = entryFor(event)
  if (!entry) return { icon: "household", sentence: say(actor(event), " changed something") }
  return { icon: entry.icon, ...entry.one({ event, timeZone, scope }) }
}

/** A row in words: its one event, or how many there were. */
export function rowWording(row: ActivityRow, timeZone: string, scope: Scope): Wording {
  const [event] = row.events
  const single = eventWording(event, timeZone, scope)
  const entry = entryFor(event)
  if (row.events.length === 1 || !entry) return single
  const [verb, things, after = ""] = entry.many
  const chores = new Set(row.events.map((each) => each.choreId))
  // Several turns of one chore aren't several chores, and an event can cover more than one turn.
  const turns = row.events.reduce((sum, each) => sum + (each.turns ?? 1), 0)
  const count =
    things === "chores" && chores.size === 1
      ? [b(`${turns} turns`), " of ", chore({ event, timeZone, scope })]
      : [b(`${things === "chores" ? chores.size : row.events.length} ${things}`)]
  return {
    icon: single.icon,
    sentence: say(actor(event), ` ${verb} `, ...count, ...(after ? [after] : [])),
  }
}

/** What one event of an opened group is about: its chore, post or item, or its person. */
export function groupItemTitle(event: ActivityEvent) {
  return event.title ?? event.subject?.name ?? "Something"
}
