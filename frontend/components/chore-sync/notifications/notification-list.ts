import { dayKeyIn, formatClockTime, formatMediumDate, formatShortDate } from "@/lib/datetime"
import type { Notification } from "@/lib/notifications/api"

export function deliveredTime(item: Notification) {
  return item.deliveredAt ?? item.sentAt ?? item.createdAt
}

export type DayGroup = { label: "Today" | "Yesterday" | "Earlier"; items: Notification[] }

/** Groups the list (newest first) by day in {@link timeZone}. Empty days are left out. */
export function groupByDay(items: Notification[], timeZone: string, now = new Date()) {
  const today = dayKeyIn(now, timeZone)
  const yesterday = dayBefore(today)
  const groups: DayGroup[] = [
    { label: "Today", items: [] },
    { label: "Yesterday", items: [] },
    { label: "Earlier", items: [] },
  ]
  for (const item of items) {
    const day = dayKeyIn(deliveredTime(item), timeZone)
    // A phone clock behind the server's can put a new one "tomorrow": it's still today's.
    groups[day >= today ? 0 : day === yesterday ? 1 : 2].items.push(item)
  }
  return groups.filter((group) => group.items.length > 0)
}

function dayBefore(day: string) {
  const [year, month, date] = day.split("-").map(Number)
  return new Date(Date.UTC(year, month - 1, date - 1)).toISOString().slice(0, 10)
}

/** "2:00 PM" for today and yesterday, "Dec 21" before that, "Dec 21, 2025" for another year. */
export function rowTime(
  item: Notification,
  group: DayGroup["label"],
  timeZone: string,
  now = new Date(),
) {
  const at = deliveredTime(item)
  if (group !== "Earlier") return formatClockTime(at, timeZone)
  const sameYear = dayKeyIn(at, timeZone).slice(0, 4) === dayKeyIn(now, timeZone).slice(0, 4)
  return sameYear ? formatShortDate(at, timeZone) : formatMediumDate(at, timeZone)
}
