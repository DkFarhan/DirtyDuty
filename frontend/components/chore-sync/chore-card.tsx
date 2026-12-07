import type { AssignmentDTO } from "@/lib/household/chores"
import { formatClockTime, formatWeekdayDate } from "@/lib/datetime"

/**
 * Home, My Chores and the sheets use one format whatever the device's locale: "Thu, Dec 3" and
 * 12-hour "6:00 PM", in the household's time zone.
 */
export function assignmentDate(assignment: AssignmentDTO, householdTimezone: string) {
  const scheduledDate = /^\d{4}-\d{2}-\d{2}/.exec(assignment.scheduledFor)
  const dateLabel = scheduledDate ? formatWeekdayDate(scheduledDate[0]) : assignment.scheduledFor
  const timeLabel = assignmentTime(assignment, householdTimezone)
  return timeLabel ? `${dateLabel} · ${timeLabel}` : dateLabel
}

export function assignmentTime(assignment: AssignmentDTO, householdTimezone: string) {
  if (!assignment.dueAt) return null
  const dueDate = new Date(assignment.dueAt)
  if (Number.isNaN(dueDate.getTime())) return null
  return formatClockTime(dueDate, householdTimezone)
}

export function assignmentAssigneeNames(assignment: AssignmentDTO, currentUserId: string) {
  if (!assignment.assignees.length) return "No assignee"
  const assignees = [
    ...assignment.assignees.filter(({ userId }) => userId === currentUserId),
    ...assignment.assignees.filter(({ userId }) => userId !== currentUserId),
  ]
  const names = assignees.map(({ userId, displayName }) =>
    userId === currentUserId ? "You" : displayName,
  )
  return names.join(", ")
}
