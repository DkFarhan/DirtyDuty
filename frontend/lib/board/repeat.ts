/**
 * Repeating Board events (C1): the When sheet's "Repeats" presets, and the one "Repeats …" wording
 * the form, the card and the details share. Rules are the chores' RRULE subset (recurrence.ts);
 * there is no second recurrence editor: Custom… is the chore form's.
 */
import type { CustomSchedule } from "@/lib/household/chore-quick-form"
import {
  INTERVAL_UNIT,
  MONTHS,
  WEEKDAYS,
  buildRecurrenceRule,
  defaultRecurrence,
  describeRecurrence,
  parseRecurrenceRule,
  type Recurrence,
} from "@/lib/household/recurrence"

export type RepeatChoice = "NONE" | "WEEKLY" | "BIWEEKLY" | "MONTHLY" | "YEARLY" | "CUSTOM"

export const REPEAT_CHOICES: { value: RepeatChoice; label: string }[] = [
  { value: "NONE", label: "Doesn't repeat" },
  { value: "WEEKLY", label: "Every week" },
  { value: "BIWEEKLY", label: "Every 2 weeks" },
  { value: "MONTHLY", label: "Every month" },
  { value: "YEARLY", label: "Every year" },
  { value: "CUSTOM", label: "Custom…" },
]

/** A preset's rule, derived from the event's date ("YYYY-MM-DD"); null for Doesn't repeat. */
export function presetRule(choice: Exclude<RepeatChoice, "CUSTOM">, date: string): string | null {
  const base = defaultRecurrence(date)
  switch (choice) {
    case "NONE":
      return null
    case "WEEKLY":
    case "BIWEEKLY":
      return buildRecurrenceRule({
        ...base,
        frequency: "WEEKLY",
        interval: choice === "WEEKLY" ? 1 : 2,
        weekdays: base.weekdays,
      })
    case "MONTHLY":
      return buildRecurrenceRule({
        ...base,
        frequency: "MONTHLY",
        monthlyMode: "DAY",
        monthDay: base.monthDay,
      })
    case "YEARLY":
      return buildRecurrenceRule({ ...base, frequency: "YEARLY" })
  }
}

/** What a preset means for this date: "On Wednesdays", "Every other Wednesday", "On the 20th". */
export function presetHint(choice: Exclude<RepeatChoice, "CUSTOM">, date: string): string {
  const base = defaultRecurrence(date)
  const weekday = WEEKDAYS.find((day) => day.key === base.weekdays[0])?.label ?? ""
  switch (choice) {
    case "NONE":
      return "Just this date"
    case "WEEKLY":
      return `On ${weekday}s`
    case "BIWEEKLY":
      return `Every other ${weekday}`
    case "MONTHLY":
      return base.monthDay >= 29
        ? `On the ${ordinal(base.monthDay)}, or the month's last day`
        : `On the ${ordinal(base.monthDay)}`
    case "YEARLY":
      return `On ${MONTHS[base.yearMonth - 1].short} ${base.yearDay}`
  }
}

/** Which row a stored rule shows as for this date: a preset it equals, or Custom…. */
export function choiceFor(rule: string | null, endsOn: string, date: string): RepeatChoice {
  if (!rule) return "NONE"
  if (endsOn) return "CUSTOM"
  for (const choice of ["WEEKLY", "BIWEEKLY", "MONTHLY", "YEARLY"] as const) {
    if (presetRule(choice, date) === rule) return choice
  }
  return "CUSTOM"
}

/**
 * The Custom… editor's starting values: the stored rule when it is one the editor can show,
 * otherwise weekly on the event's weekday. Seasonality is off: it isn't offered for posts.
 */
export function customFor(rule: string | null, endsOn: string, date: string): CustomSchedule {
  const parsed = rule ? parseRecurrenceRule(rule, date) : null
  const recurrence: Recurrence =
    parsed && parsed.frequency !== "ONCE" ? parsed : { ...defaultRecurrence(date) }
  return {
    recurrence: { ...recurrence, activeMonths: [] },
    seasonal: false,
    endMode: recurrence.count !== null ? "COUNT" : endsOn ? "DATE" : "NEVER",
    count: recurrence.count ?? 10,
    endsOn,
  }
}

function shortDay(isoDate: string) {
  const [, month, day] = isoDate.split("-").map(Number)
  return month && day ? `${MONTHS[month - 1].short} ${day}` : isoDate
}

function ordinal(day: number) {
  const mod100 = day % 100
  if (mod100 >= 11 && mod100 <= 13) return `${day}th`
  return `${day}${{ 1: "st", 2: "nd", 3: "rd" }[day % 10] ?? "th"}`
}

/** "every week", "every 2 weeks", "every month on the 1st", "every year", or a short custom line. */
function cadence(recurrence: Recurrence) {
  const { frequency, interval } = recurrence
  if (frequency === "ONCE") return null
  const oneWeekday = frequency === "WEEKLY" && recurrence.weekdays.length === 1
  if (frequency === "WEEKLY" && oneWeekday && interval <= 2) {
    return interval === 1 ? "every week" : "every 2 weeks"
  }
  if (frequency === "MONTHLY" && recurrence.monthlyMode === "DAY" && interval === 1) {
    return `every month on the ${ordinal(recurrence.monthDay)}`
  }
  if (frequency === "YEARLY" && interval === 1) return "every year"
  if (frequency === "DAILY") {
    return interval === 1 ? "every day" : `every ${interval} ${INTERVAL_UNIT.DAILY[1]}`
  }
  // Anything else: the chore editor's own description, without its count or end.
  const line = describeRecurrence({ ...recurrence, count: null, activeMonths: [] })
  return line.charAt(0).toLowerCase() + line.slice(1)
}

/**
 * The one "Repeats …" wording: "Repeats every week", "Repeats every month on the 1st · until
 * Mar 1", "Repeats every 2 weeks · 6 more times". {@code remaining} is how many dates are still to
 * come after this one (a saved series); without it, a count reads as the total ("10 times").
 * Null when the rule doesn't repeat or can't be read.
 */
export function repeatsLabel(
  rule: string | null | undefined,
  options: { startsOn?: string; endsOn?: string | null; remaining?: number | null } = {},
): string | null {
  if (!rule) return null
  const recurrence = parseRecurrenceRule(rule, options.startsOn || "2000-01-03")
  const words = recurrence ? cadence(recurrence) : null
  if (!recurrence || !words) return null
  let end = ""
  if (options.remaining !== undefined && options.remaining !== null) {
    end =
      options.remaining === 0
        ? " · last time"
        : ` · ${options.remaining} more ${options.remaining === 1 ? "time" : "times"}`
  } else if (recurrence.count !== null) {
    end = ` · ${recurrence.count} ${recurrence.count === 1 ? "time" : "times"}`
  } else if (options.endsOn) {
    end = ` · until ${shortDay(options.endsOn)}`
  }
  return `Repeats ${words}${end}`
}

/** The label for a saved post's series, as the card and the details show it. */
export function seriesLabel(series: {
  rule: string
  startsOn: string
  endsOn: string | null
  remainingCount: number | null
}): string | null {
  return repeatsLabel(series.rule, {
    startsOn: series.startsOn,
    endsOn: series.endsOn,
    remaining: series.remainingCount,
  })
}
