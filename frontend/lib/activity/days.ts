import { dayKeyIn, formatMediumDate, formatWeekdayDate, formatWeekdayShort } from "@/lib/datetime"
import type { ActivityRow } from "./api"
import { addDays } from "./filters"

/** One day of the list: "Today" with "Thu, Dec 24" beside it, or "Mon, Dec 21" alone. */
export type ActivityDay = { day: string; heading: string; date: string | null; rows: ActivityRow[] }

/** Groups rows (newest first) by their day in {@link timeZone}. */
export function groupByDay(rows: ActivityRow[], timeZone: string, today: string): ActivityDay[] {
  const days: ActivityDay[] = []
  for (const row of rows) {
    const at = dayKeyIn(row.events[0].occurredAt, timeZone)
    // A phone clock behind the server's can put a new one "tomorrow": it's still today's.
    const day = at > today ? today : at
    if (days.at(-1)?.day !== day) days.push({ ...headingFor(day, today), day, rows: [] })
    days.at(-1)!.rows.push(row)
  }
  return days
}

function headingFor(day: string, today: string) {
  const date =
    day.slice(0, 4) === today.slice(0, 4)
      ? formatWeekdayDate(day)
      : `${formatWeekdayShort(day)}, ${formatMediumDate(day)}`
  if (day === today) return { heading: "Today", date }
  if (day === addDays(today, -1)) return { heading: "Yesterday", date }
  return { heading: date, date: null }
}
