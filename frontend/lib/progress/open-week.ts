import { dayKeyIn, hourIn, todayIn } from "@/lib/datetime"
import { addDays, weekStart } from "@/lib/household/calendar"
import type { AssignmentDTO } from "@/lib/household/chores"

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

/**
 * Whether completing {@link assignment} now adds to the completer's Done in the open Progress
 * week: a chore counts in the week of its due date (the local date of its deadline, or its day
 * without one), so one due in another week doesn't; a When-needed job with no deadline counts in
 * the week that is open when it is done.
 */
export function completionCountsInOpenWeek(
  assignment: Pick<AssignmentDTO, "dueAt" | "scheduledFor" | "kind">,
  timeZone: string,
  now: Date = new Date(),
) {
  const open = openProgressWeek(timeZone, now)
  if (!assignment.dueAt && assignment.kind === "AS_NEEDED") return true
  const dueDate = assignment.dueAt ? dayKeyIn(assignment.dueAt, timeZone) : assignment.scheduledFor
  return Boolean(dueDate) && weekStart(dueDate) === open
}
