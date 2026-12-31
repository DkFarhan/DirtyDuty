import type { AssignmentDTO } from "@/lib/household/chores"
import { dueClockTime, formatWeekdayDate } from "@/lib/datetime"
import { firstName } from "@/lib/names"

/**
 * Home, My Chores and the sheets use one format whatever the device's locale: "Thu, Dec 3" and
 * 12-hour "6:00 PM", in the household's time zone.
 */
export function assignmentDate(assignment: AssignmentDTO, householdTimezone: string) {
  const scheduledDate = /^\d{4}-\d{2}-\d{2}/.exec(assignment.scheduledFor)
  // A job asked for today can have until tomorrow: the day goes with the time.
  const dateLabel =
    assignment.kind === "AS_NEEDED" && assignment.dueAt
      ? formatWeekdayDate(assignment.dueAt, householdTimezone)
      : scheduledDate
        ? formatWeekdayDate(scheduledDate[0])
        : assignment.scheduledFor
  const timeLabel = assignmentTime(assignment, householdTimezone)
  return timeLabel ? `${dateLabel} · ${timeLabel}` : dateLabel
}

/** "6:00 PM"; null for no deadline or one without a time. */
export function assignmentTime(assignment: AssignmentDTO, householdTimezone: string) {
  return dueClockTime(
    assignment.dueAt,
    householdTimezone,
    assignment.kind,
    assignment.dueTimeFromFlag,
  )
}

export function assignmentAssigneeNames(assignment: AssignmentDTO, currentUserId: string) {
  if (!assignment.assignees.length) return "No assignee"
  const assignees = [
    ...assignment.assignees.filter(({ userId }) => userId === currentUserId),
    ...assignment.assignees.filter(({ userId }) => userId !== currentUserId),
  ]
  const names = assignees.map(({ userId, displayName }) =>
    userId === currentUserId ? "You" : firstName(displayName),
  )
  return names.join(", ")
}
