import { formatMonthYear, formatShortDate } from "@/lib/datetime"
import type { ActivityCategory, ActivityQuery } from "./api"
import { dayRange } from "./fields"
import { CATEGORY_WORDS } from "./wording"

/** The most the search box takes, as the server's limit. */
export const MAX_SEARCH = 100
/** How long typing must pause before searching. */
export const SEARCH_PAUSE_MS = 300

/** Days are in the household's time zone; both ends count. */
export type DateFilter =
  { kind: "TODAY" | "LAST_7" | "LAST_30" } | { kind: "DATES"; from: string; to: string }

export type ActivityFilters = {
  search: string
  people: { key: string; name: string }[]
  categories: ActivityCategory[]
  date: DateFilter | null
}

export const NO_FILTERS: ActivityFilters = { search: "", people: [], categories: [], date: null }

export const DATE_LABELS = {
  TODAY: "Today",
  LAST_7: "Last 7 days",
  LAST_30: "Last 30 days",
} as const

export function hasPickedFilters({ people, categories, date }: ActivityFilters) {
  return people.length > 0 || categories.length > 0 || date !== null
}

export function isNarrowed(filters: ActivityFilters) {
  return filters.search.trim() !== "" || hasPickedFilters(filters)
}

/** {@link day} moved by whole days ("2026-12-24", -6 → "2026-12-18"). */
export function addDays(day: string, days: number) {
  const [year, month, date] = day.split("-").map(Number)
  return new Date(Date.UTC(year, month - 1, date + days)).toISOString().slice(0, 10)
}

/** The first day Activity still has: 12 months back (Feb 29 → Feb 28). */
export function earliestDay(today: string) {
  const [year, month, date] = today.split("-").map(Number)
  const lastOfMonth = new Date(Date.UTC(year - 1, month, 0)).getUTCDate()
  return new Date(Date.UTC(year - 1, month - 1, Math.min(date, lastOfMonth)))
    .toISOString()
    .slice(0, 10)
}

export function toQuery(filters: ActivityFilters, today: string): ActivityQuery {
  const { date } = filters
  const back = { TODAY: 0, LAST_7: 6, LAST_30: 29 }
  return {
    search: filters.search.trim(),
    people: filters.people.map((person) => person.key),
    categories: filters.categories,
    from: !date ? null : date.kind === "DATES" ? date.from : addDays(today, -back[date.kind]),
    to: !date ? null : date.kind === "DATES" ? date.to : today,
  }
}

/** What a filter's chip says: its name, the one thing picked, or how many. */
export function personChip(people: ActivityFilters["people"]) {
  if (people.length === 0) return "Person"
  return people.length === 1 ? people[0].name : `${people.length} people`
}

export function typeChip(categories: ActivityCategory[]) {
  if (categories.length === 0) return "Type"
  return categories.length === 1 ? CATEGORY_WORDS[categories[0]].name : `${categories.length} types`
}

export function dateChip(date: DateFilter | null) {
  if (!date) return "Date"
  if (date.kind !== "DATES") return DATE_LABELS[date.kind]
  const sameMonth = formatMonthYear(date.from) === formatMonthYear(date.to)
  if (sameMonth && date.from !== date.to) {
    return `${formatShortDate(date.from)} to ${Number(date.to.slice(8))}`
  }
  return dayRange(date.from, date.to) ?? "Date"
}
