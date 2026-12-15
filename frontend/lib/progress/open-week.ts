import { hourIn, todayIn } from "@/lib/datetime"
import { addDays, weekStart } from "@/lib/household/calendar"

/** The open week closes on the following Monday at this local hour (the server's rule). */
const CLOSE_HOUR = 12

/**
 * The Monday ("YYYY-MM-DD") of the open Progress week in the household's zone: the calendar week,
 * except on Monday before noon, when last week is still open.
 */
export function openProgressWeek(timeZone: string, now: Date = new Date()) {
  const today = todayIn(timeZone, now)
  const monday = weekStart(today)
  if (monday === today && hourIn(now, timeZone) < CLOSE_HOUR) return weekStart(addDays(today, -1))
  return monday
}
