import {
  clockLabel,
  EFFORTS,
  PRIORITIES,
  weeksLabel,
  WHO_LABELS,
} from "@/lib/household/chore-quick-form"
import type { IntervalUnit, ReminderMode, ScheduleKind } from "@/lib/household/chores"
import { describeChoreSchedule } from "@/lib/household/recurrence"
import { reminderLevelLabel } from "@/lib/household/reminder-levels"
import { repeatsLabel } from "@/lib/board/repeat"
import { formatShortDate, formatWeekdayDate } from "@/lib/datetime"
import type { ActivityChange, ActivityEvent, ActivityPerson } from "./api"

/** One line of "what changed": two values, or (only {@link text}) one thing to say about it. */
export type FieldChange = { label: string; from: string | null; to: string | null; text?: string }

/** Everyone, whatever their number: "Farhan, Salman". */
export function allNames(people: ActivityPerson[]) {
  return people.map((person) => person.name).join(", ")
}

export const POST_TYPES: Record<string, string> = {
  EVENT: "Event",
  PROBLEM: "Problem",
  HEADS_UP: "Heads-up",
}

const NOTIFY: Record<string, string> = {
  EVERYONE: "Everyone",
  NONE: "No one",
  PICKED: "Some people",
}
const ROLES: Record<string, string> = { OWNER: "Owner", ADMIN: "Admin", MEMBER: "Member" }

const yesNo = (value: string) => (value === "true" ? "Yes" : "No")
const onOff = (value: string) => (value === "true" ? "On" : "Off")
const number = (value: string) => Number.parseInt(value, 10)
const known = (words: Record<string, string>) => (value: string) => words[value] ?? "Changed"
const time = (value: string) => clockLabel(value)

type FieldWords = {
  label: string
  /** The stored value in the app's words. */
  value?: (value: string) => string
  /** What no value is called. */
  none?: string
}

/** The fields of an edit, called what their form or settings screen calls them. */
const FIELDS: Record<string, FieldWords> = {
  title: { label: "Name" },
  notes: { label: "Notes" },
  steps: { label: "Steps" },
  category: { label: "Category", none: "None" },
  icon: { label: "Icon" },
  priority: {
    label: "Priority",
    value: (value) => PRIORITIES.find((priority) => priority.value === value)?.label ?? "Changed",
  },
  difficulty: { label: "Effort", value: (value) => EFFORTS[number(value) - 1] ?? "Changed" },
  minutes: {
    label: "Takes about",
    value: (value) => (value === "1" ? "1 minute" : `${value} minutes`),
  },
  verification: { label: "Needs approval", value: yesNo },
  reminders: {
    label: "Reminders",
    value: (value) => reminderLevelLabel(value as ReminderMode),
  },
  startsOn: { label: "Starts", value: (value) => formatWeekdayDate(value) },
  endsOn: { label: "Ends", value: (value) => formatWeekdayDate(value), none: "Never" },
  dueTime: { label: "Due time", value: time, none: "Any time" },
  peopleNeeded: {
    label: "Each time",
    value: (value) => (value === "1" ? "1 person" : `${value} people`),
  },
  type: { label: "Type", value: known(POST_TYPES) },
  day: { label: "When", value: (value) => formatWeekdayDate(value), none: "No date" },
  startTime: { label: "Start time", value: time, none: "All day" },
  endTime: { label: "End time", value: time },
  pinned: { label: "Pin to house info", value: onOff },
  notify: { label: "Notify", value: known(NOTIFY) },
  notifiedPeople: { label: "People to notify", none: "No one" },
  people: { label: "People", none: "No one" },
  name: { label: "Household name" },
  description: { label: "A little about this home" },
  wallOfShame: { label: "Wall of Shame", value: onOff },
  role: { label: "Role", value: known(ROLES) },
  owner: { label: "Owner" },
}

/** The same field has another name outside the chore form. */
const LABELS: Partial<Record<string, Record<string, string>>> = {
  CHORE_EDITED: { title: "What needs doing?" },
  POST_EDITED: { title: "Title", notes: "Details" },
  ITEM_EDITED: { title: "Item", notes: "Note" },
  HOUSEHOLD_SETTINGS_CHANGED: { reminders: "Reminders for new chores" },
}

export function find(event: ActivityEvent, field: string): ActivityChange | undefined {
  return event.changes.find((change) => change.field === field)
}

function valueOf(field: string, value: string | null) {
  const words = FIELDS[field]
  if (value === null || value === "") return words?.none ?? "Not set"
  return words?.value ? words.value(value) : value
}

const REPEAT_FIELDS = ["kind", "repeat", "interval", "backstopDays"]

/** How often, before and after: its kind, rule, interval and deadline read as one thing. */
export function repeatChange(event: ActivityEvent, side: "from" | "to"): string | null {
  const [kind, repeat, interval, backstop] = REPEAT_FIELDS.map((field) => find(event, field))
  if (!kind && !repeat && !interval && !backstop) return null
  const rule = repeat?.[side] ?? null
  const every = interval?.[side] ?? null
  const [count, unit] = every?.split(" ") ?? []
  // Only what changed is kept: an unchanged kind follows from which of the others did.
  const kindThen =
    kind?.[side] ?? (repeat ? "CALENDAR" : interval ? "AFTER_COMPLETION" : "AS_NEEDED")
  if (kindThen === "CALENDAR" && !rule) return null
  if (kindThen === "AFTER_COMPLETION" && !every) return null
  return describeChoreSchedule({
    kind: kindThen as ScheduleKind,
    recurrenceRule: rule,
    startsOn: find(event, "startsOn")?.[side] ?? null,
    intervalCount: count ? number(count) : null,
    intervalUnit: (unit as IntervalUnit) ?? null,
    backstopDays: backstop?.[side] ? number(backstop[side]) : null,
  })
}

const STRATEGIES: Record<string, string> = {
  FIXED: WHO_LABELS.SOMEONE,
  ROUND_ROBIN: WHO_LABELS.TURNS,
  BALANCED: WHO_LABELS.BALANCED,
  RANDOM: WHO_LABELS.RANDOM,
}

function strategyChange(event: ActivityEvent, side: "from" | "to") {
  const strategy = find(event, "strategy")?.[side]
  const weeks = find(event, "rotationWeeks")?.[side]
  if (weeks) return `${WHO_LABELS.WEEKS} · ${weeksLabel(number(weeks))}`
  // Leaving Week by week for plain turns keeps the strategy.
  return strategy ? (STRATEGIES[strategy] ?? "Changed") : WHO_LABELS.TURNS
}

/** Each thing an edit changed, once, in the app's words and in the order it was saved. */
export function describeChanges(event: ActivityEvent): FieldChange[] {
  const lines: FieldChange[] = []
  const labels = LABELS[event.type]
  let repeats = false
  let who = false
  for (const change of event.changes) {
    const { field } = change
    const label = labels?.[field] ?? FIELDS[field]?.label ?? "Something else"
    if (change.hidden || (!FIELDS[field] && !isMerged(field))) {
      lines.push({ label, from: null, to: null, text: "Changed" })
    } else if (event.type === "POST_EDITED" && field === "repeat") {
      lines.push({ label: "Repeats", from: postRepeats(change.from), to: postRepeats(change.to) })
    } else if (REPEAT_FIELDS.includes(field)) {
      if (repeats) continue
      repeats = true
      const from = repeatChange(event, "from")
      const to = repeatChange(event, "to")
      lines.push({ label: "Repeats", from: from ?? "Not set", to: to ?? "Not set" })
    } else if (field === "strategy" || field === "rotationWeeks") {
      if (who) continue
      who = true
      lines.push({
        label: "Who does it",
        from: strategyChange(event, "from"),
        to: strategyChange(event, "to"),
      })
    } else if (field === "everyone") {
      lines.push({
        label: "Everyone, including new members",
        from: change.from === "true" ? "Yes" : "No",
        to: change.to === "true" ? "Yes" : "No",
      })
    } else if (field === "icon") {
      lines.push({ label, from: null, to: null, text: "Changed" })
    } else if (change.people) {
      const none = FIELDS[field]?.none ?? "No one"
      lines.push({
        label,
        from: allNames(change.fromPeople) || none,
        to: allNames(change.toPeople) || none,
      })
    } else {
      lines.push({ label, from: valueOf(field, change.from), to: valueOf(field, change.to) })
    }
  }
  return lines
}

function isMerged(field: string) {
  return REPEAT_FIELDS.includes(field) || ["strategy", "rotationWeeks", "everyone"].includes(field)
}

function postRepeats(rule: string | null) {
  return repeatsLabel(rule)?.replace(/^Repeats e/, "E") ?? "Doesn’t repeat"
}

/** "Dec 24 to Dec 28", "Dec 24", or "From Dec 24" when it ends when they're back. */
export function dayRange(from: string | null | undefined, to: string | null | undefined) {
  if (!from) return to ? `Until ${formatShortDate(to)}` : null
  if (!to) return `From ${formatShortDate(from)}`
  if (from === to) return formatShortDate(from)
  return `${formatShortDate(from)} to ${formatShortDate(to)}`
}
