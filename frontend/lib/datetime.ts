/**
 * The one place the app formats dates and times, so every screen shows them the same way:
 * English ("en-US"), 12-hour clock without seconds ("6:00 PM"), in the household's time zone.
 * A missing or invalid time zone falls back to the device's, with the same en-US format.
 *
 * Every formatter accepts a Date, an epoch-millisecond number or an ISO string, and never throws.
 * A bare calendar date ("2026-12-06") is a day, not an instant: it is shown as that day whatever
 * the time zone. An unparseable string comes back as given; an invalid Date as "".
 */

export type DateInput = Date | string | number

const LOCALE = "en-US"
const CALENDAR_DATE = /^\d{4}-\d{2}-\d{2}$/

const validZones = new Map<string, boolean>()

/** {@link timeZone} if Intl accepts it, else undefined (the device's zone). */
export function resolveTimeZone(timeZone?: string | null): string | undefined {
  if (!timeZone) return undefined
  let valid = validZones.get(timeZone)
  if (valid === undefined) {
    try {
      new Intl.DateTimeFormat(LOCALE, { timeZone })
      valid = true
    } catch {
      valid = false
    }
    validZones.set(timeZone, valid)
  }
  return valid ? timeZone : undefined
}

/** The device's IANA time zone, e.g. "America/Halifax". */
export function deviceTimeZone(): string {
  return new Intl.DateTimeFormat().resolvedOptions().timeZone
}

const formatters = new Map<string, Intl.DateTimeFormat>()

function formatter(options: Intl.DateTimeFormatOptions, timeZone?: string | null) {
  // Resolve to a concrete zone so the cache key follows the device zone if it changes mid-session.
  const zone = resolveTimeZone(timeZone) ?? deviceTimeZone()
  const key = `${zone}|${JSON.stringify(options)}`
  let cached = formatters.get(key)
  if (!cached) {
    cached = new Intl.DateTimeFormat(LOCALE, { ...options, timeZone: zone })
    formatters.set(key, cached)
  }
  return cached
}

/** The instant to format and the zone to format it in; null when {@link input} isn't a date. */
function toInstant(input: DateInput, timeZone?: string | null) {
  if (typeof input === "string" && CALENDAR_DATE.test(input)) {
    const [year, month, day] = input.split("-").map(Number)
    // Noon UTC shown in UTC: the calendar day itself, on every device.
    const date = new Date(Date.UTC(year, month - 1, day, 12))
    // Date.UTC normalises out-of-range parts ("2026-13-01" → Jan 2027): reject those instead.
    const roundTrips =
      date.getUTCFullYear() === year &&
      date.getUTCMonth() === month - 1 &&
      date.getUTCDate() === day
    return roundTrips ? { date, timeZone: "UTC" } : null
  }
  const date = input instanceof Date ? input : new Date(input)
  return Number.isNaN(date.getTime()) ? null : { date, timeZone }
}

function display(
  input: DateInput,
  timeZone: string | null | undefined,
  options: Intl.DateTimeFormatOptions,
) {
  const instant = toInstant(input, timeZone)
  if (!instant) return typeof input === "string" ? input : ""
  return formatter(options, instant.timeZone).format(instant.date)
}

function parts(
  date: Date,
  timeZone: string | null | undefined,
  options: Intl.DateTimeFormatOptions,
) {
  const list = formatter(options, timeZone).formatToParts(date)
  return (type: Intl.DateTimeFormatPartTypes) =>
    list.find((part) => part.type === type)?.value ?? ""
}

const CLOCK: Intl.DateTimeFormatOptions = { hour: "numeric", minute: "2-digit", hour12: true }

/** "6:00 PM". */
export function formatClockTime(input: DateInput, timeZone?: string | null) {
  return display(input, timeZone, CLOCK)
}

/**
 * The time a chore is due by, as {@link formatClockTime} ("8:00 PM"), or null when it has no time
 * to show: no deadline (a calendar chore with no time set), or an open copy with no due time, whose
 * fallback deadline is the end of its day (23:59 in the household's zone). A calendar chore's
 * explicit 23:59 shows as "11:59 PM", and so does one "Needs doing" gave
 * (`timeFromFlag`, from the server).
 */
export function dueClockTime(
  dueAt: DateInput | null | undefined,
  timeZone?: string | null,
  kind?: string | null,
  timeFromFlag = false,
) {
  if (dueAt === null || dueAt === undefined || dueAt === "") return null
  const instant = toInstant(dueAt, timeZone)
  if (!instant) return null
  const openCopy = kind !== null && kind !== undefined && kind !== "CALENDAR"
  if (openCopy && !timeFromFlag && clockIn(instant.timeZone, instant.date) === END_OF_DAY)
    return null
  return formatClockTime(instant.date, instant.timeZone)
}

const END_OF_DAY = "23:59"

/** "6 PM": the hour alone. */
export function formatHour(input: DateInput, timeZone?: string | null) {
  return display(input, timeZone, { hour: "numeric", hour12: true })
}

/** "Sun". */
export function formatWeekdayShort(input: DateInput, timeZone?: string | null) {
  return display(input, timeZone, { weekday: "short" })
}

/** "Sunday". */
export function formatWeekdayLong(input: DateInput, timeZone?: string | null) {
  return display(input, timeZone, { weekday: "long" })
}

/** "Dec 6". */
export function formatShortDate(input: DateInput, timeZone?: string | null) {
  return display(input, timeZone, { month: "short", day: "numeric" })
}

/** "Sun, Dec 6". */
export function formatWeekdayDate(input: DateInput, timeZone?: string | null) {
  return display(input, timeZone, { weekday: "short", month: "short", day: "numeric" })
}

/** "Sunday, Dec 6". */
export function formatLongWeekdayDate(input: DateInput, timeZone?: string | null) {
  return display(input, timeZone, { weekday: "long", month: "short", day: "numeric" })
}

/** "Sunday, December 6". */
export function formatFullWeekdayDate(input: DateInput, timeZone?: string | null) {
  return display(input, timeZone, { weekday: "long", month: "long", day: "numeric" })
}

/** "Dec 6, 2026". */
export function formatMediumDate(input: DateInput, timeZone?: string | null) {
  return display(input, timeZone, { month: "short", day: "numeric", year: "numeric" })
}

/** "December 6, 2026". */
export function formatLongDate(input: DateInput, timeZone?: string | null) {
  return display(input, timeZone, { month: "long", day: "numeric", year: "numeric" })
}

/** "Dec 6, 2026, 6:00 PM". */
export function formatDateTime(input: DateInput, timeZone?: string | null) {
  return display(input, timeZone, { month: "short", day: "numeric", year: "numeric", ...CLOCK })
}

/** "Dec 2026". */
export function formatMonthYear(input: DateInput, timeZone?: string | null) {
  return display(input, timeZone, { month: "short", year: "numeric" })
}

/** "December". */
export function formatMonthLong(input: DateInput, timeZone?: string | null) {
  return display(input, timeZone, { month: "long" })
}

let relativeDays: Intl.RelativeTimeFormat | undefined

/** "tomorrow", "in 3 days", "yesterday". */
export function formatRelativeDays(days: number) {
  relativeDays ??= new Intl.RelativeTimeFormat(LOCALE, { numeric: "auto" })
  return relativeDays.format(days, "day")
}

/** The calendar day ("2026-12-06") of an instant in a time zone; "" for an invalid date. */
export function dayKeyIn(input: DateInput, timeZone?: string | null) {
  if (typeof input === "string" && CALENDAR_DATE.test(input)) return input
  const instant = toInstant(input, timeZone)
  if (!instant) return typeof input === "string" ? input : ""
  const part = parts(instant.date, instant.timeZone, {
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
  })
  return `${part("year")}-${part("month")}-${part("day")}`
}

/** Today's date ("2026-12-06") in the household's time zone, falling back to the device's. */
export function todayIn(timeZone?: string | null, now: Date = new Date()) {
  return dayKeyIn(now, timeZone)
}

/** The 24-hour wall-clock time ("18:05") in a time zone; "" for an invalid date. */
export function clockIn(timeZone?: string | null, at: DateInput = new Date()) {
  const instant = toInstant(at, timeZone)
  if (!instant) return ""
  const part = parts(instant.date, instant.timeZone, {
    hour: "2-digit",
    minute: "2-digit",
    hourCycle: "h23",
  })
  return `${part("hour")}:${part("minute")}`
}

/** The hour of the day, 0–23, in a time zone. */
export function hourIn(input: DateInput, timeZone?: string | null) {
  const time = clockIn(timeZone, input)
  return time ? Number(time.slice(0, 2)) : 0
}

/** A countdown as minutes and seconds ("0:59"), rounding up to the next whole second. */
export function formatCountdown(milliseconds: number) {
  const seconds = Math.max(0, Math.ceil(milliseconds / 1000))
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, "0")}`
}

/**
 * A time zone as people say it: "Pacific Time (Los Angeles)" for "America/Los_Angeles". Uses
 * Intl's generic zone name and the IANA city; falls back to the IANA id when Intl has no name for
 * it (or only an offset such as "GMT+05:30") or doesn't know the zone.
 */
export function formatTimeZoneName(timeZone: string | null | undefined) {
  if (!timeZone) return ""
  let name: string
  try {
    name =
      new Intl.DateTimeFormat(LOCALE, { timeZone, timeZoneName: "longGeneric" })
        .formatToParts(new Date())
        .find((part) => part.type === "timeZoneName")?.value ?? ""
  } catch {
    return timeZone
  }
  if (!name || /^GMT|^UTC/.test(name)) return timeZone
  const city = timeZone.split("/").pop()?.replace(/_/g, " ") ?? ""
  return city && city !== timeZone ? `${name} (${city})` : name
}
