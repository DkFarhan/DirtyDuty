import {
  formatClockTime,
  formatMediumDate,
  formatWeekdayDate,
  formatWeekdayShort,
} from "@/lib/datetime"
import type { ActivityCategory, ActivityEvent, ActivityRow } from "./api"
import { allNames, dayRange, describeChanges, find, POST_TYPES, type FieldChange } from "./fields"
import {
  awayDays,
  automaticReason,
  CATEGORY_WORDS,
  closedReason,
  doneBy,
  eventWording,
  groupItemTitle,
  mayBeAwayLimit,
  rowWording,
  sentenceText,
  type Wording,
} from "./wording"

/** A turn's day, with its time under it. */
type Moment = { day: string; time: string | null }

export type ActivityDetails = {
  eyebrow: string
  title: string
  icon: Wording["icon"]
  moved: { from: Moment; to: Moment } | null
  changes: FieldChange[]
  facts: { label: string; value: string }[]
  note: string | null
  /** The chore to see the history of. */
  chore: { id: string; title: string } | null
}

/** "Thu, Dec 24, 2026 at 2:14 PM". */
function fullTime(at: string, timeZone: string) {
  return `${formatWeekdayShort(at, timeZone)}, ${formatMediumDate(at, timeZone)} at ${formatClockTime(at, timeZone)}`
}

function moved(event: ActivityEvent, timeZone: string): ActivityDetails["moved"] {
  if (event.type !== "TURN_MOVED") return null
  const day = find(event, "day")
  const due = find(event, "dueAt")
  const from = day?.from ?? event.day
  const to = day?.to ?? event.day
  if (!from || !to) return null
  const moment = (on: string, at: string | null): Moment => ({
    day: formatWeekdayDate(on),
    time: at ? formatClockTime(at, timeZone) : null,
  })
  return {
    from: moment(from, due ? due.from : event.dueAt),
    to: moment(to, due ? due.to : event.dueAt),
  }
}

/** Said by the sentence already, or shown another way. */
const SAID = new Set(["day", "dueAt", "handler", "claimedBy", "neededToday"])

function changesOf(event: ActivityEvent, timeZone: string): FieldChange[] {
  const { change } = eventWording(event, timeZone, "household")
  switch (event.type) {
    case "TURN_MOVED":
    case "AWAY_SET":
    case "AWAY_CANCELLED":
    case "AWAY_ENDED":
    case "POST_HANDLED":
    case "POST_RELEASED":
    case "ITEM_CLAIMED":
    case "ITEM_RELEASED":
    case "ITEM_NEEDED_TODAY":
      return []
    case "AWAY_CHANGED":
      return change ? [{ label: "Away dates", ...change }] : []
    case "CHORE_UNDONE":
    case "ITEM_UNBOUGHT":
      return change ? [{ label: "Status", ...change }] : []
    case "OWNERSHIP_TRANSFERRED":
      return change ? [{ label: "Owner", ...change }] : []
    case "TURN_REASSIGNED":
    case "REQUEST_ACCEPTED":
      return describeChanges(event)
        .filter((_, index) => event.changes[index]?.field === "people")
        .map((line) => ({ ...line, label: "Whose turn" }))
    case "CHORE_CREATED":
      return describeChanges(event).map(({ label, to }) => ({
        label,
        from: null,
        to: null,
        text: to ?? "Not set",
      }))
    default:
      return describeChanges({
        ...event,
        changes: event.changes.filter(
          (each) => !SAID.has(each.field) || event.type === "POST_EDITED",
        ),
      })
  }
}

function factsOf(event: ActivityEvent, timeZone: string) {
  const facts: { label: string; value: string }[] = []
  const add = (label: string, value: string | null | undefined) => {
    if (value) facts.push({ label, value })
  }
  const { type } = event
  const day = event.day ? formatWeekdayDate(event.day) : null
  if (type === "CHORE_COMPLETED" && event.dueAt && !event.backfilled) {
    const due = event.dueAt
    add("Was due", `${formatWeekdayDate(due, timeZone)} at ${formatClockTime(due, timeZone)}`)
  }
  if (["CHORE_UNDONE", "TURN_SKIPPED", "TURN_UNSKIPPED", "TURN_REASSIGNED"].includes(type)) {
    const last = event.turns && event.turns > 1 && event.lastDay
    add(last ? "For days" : "For", last ? dayRange(event.day, event.lastDay) : day)
  }
  if (type.startsWith("REQUEST_")) {
    add("For", day)
    if (event.requestType === "SWAP" && event.swapTitle) {
      const swapDay = event.swapDay ? `, ${formatWeekdayDate(event.swapDay)}` : ""
      add("In return", `${event.swapTitle}${swapDay}`)
    }
    if (type !== "REQUEST_SENT") add("Asked by", event.requestedBy?.name)
    if (type !== "REQUEST_ACCEPTED") add("Asked", event.asked?.name ?? "Everyone")
  }
  if (type === "AWAY_SET") {
    add("Dates", awayDays(event, "to"))
  } else if (type === "AWAY_CANCELLED") {
    add("Dates", awayDays(event, "from"))
  }
  add("List", event.type.startsWith("ITEM_") ? event.listTitle : null)
  if (type.startsWith("POST_") && !event.awayNotice && !find(event, "type")) {
    add("Type", POST_TYPES[event.postType ?? ""])
  }
  if (event.allFuture) add("Dates", "This and later ones")
  const byWhom = doneBy(event)
  add("Done by", byWhom.length > 0 ? allNames(byWhom) : "DirtyDuty, automatically")
  if (event.assignees.length > 0 && !find(event, "people")) {
    add("Whose turn", allNames(event.assignees))
  }
  if (!event.actor) add("Why", why(event))
  return facts
}

function why(event: ActivityEvent) {
  if (event.type === "CHORE_PAUSED") return "Nobody is left to do it"
  if (event.type === "REQUEST_CLOSED") return closedReason(event)
  const reason = automaticReason(event)
  const limit =
    event.cause?.type === "AWAY_CHANGED" &&
    event.cause.untilBack == null &&
    mayBeAwayLimit(event.cause.awayUntil, event.occurredAt)
  const until = limit ? null : event.cause?.awayUntil
  return reason?.endsWith(" is away") && until
    ? `${reason} until ${formatWeekdayDate(until).replace(/^\w+, /, "")}`
    : reason
}

/** Everything a row's details show (Figma D1–D7). */
export function detailsOf(row: ActivityRow, timeZone: string): ActivityDetails {
  const [event] = row.events
  const { icon, sentence } = rowWording(row, timeZone, "household")
  const when = { label: "When", value: fullTime(event.occurredAt, timeZone) }
  const base = {
    eyebrow: event.category
      ? (CATEGORY_WORDS[event.category as ActivityCategory]?.name ?? "Activity")
      : "Activity",
    title: sentenceText(sentence),
    icon,
  }
  if (row.events.length > 1) {
    return {
      ...base,
      moved: null,
      changes: row.events.map((each) => {
        const { change, detail } = eventWording(each, timeZone, "household")
        return {
          label: groupItemTitle(each),
          from: change?.from ?? null,
          to: change?.to ?? null,
          text: change ? undefined : (detail ?? ""),
        }
      }),
      facts: [when, { label: "Done by", value: event.actor?.name ?? "DirtyDuty, automatically" }],
      note: null,
      chore: null,
    }
  }
  return {
    ...base,
    moved: moved(event, timeZone),
    changes: changesOf(event, timeZone),
    facts: [when, ...factsOf(event, timeZone)],
    note: event.backfilled
      ? "This happened before Activity started, so only the completion was saved."
      : null,
    chore: event.choreId ? { id: event.choreId, title: event.title ?? "Chore" } : null,
  }
}
