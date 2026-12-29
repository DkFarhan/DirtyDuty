import type { AssignmentDTO } from "./chores"

type Deadline = Pick<AssignmentDTO, "status" | "dueAt" | "overdue">

/** Still open and past its deadline, by the server or by the clock (so it turns without a refetch). */
export function isPastDeadline(assignment: Deadline, now: number = Date.now()) {
  if (assignment.status !== "PENDING") return false
  if (assignment.overdue) return true
  return assignment.dueAt ? new Date(assignment.dueAt).getTime() < now : false
}

/** The list with every chore that is late by {@link now} marked overdue, as the server will say. */
export function markOverdue<T extends Deadline>(assignments: T[], now: number): T[] {
  return assignments.map((assignment) =>
    !assignment.overdue && isPastDeadline(assignment, now)
      ? { ...assignment, overdue: true }
      : assignment,
  )
}

/** When the open chores that aren't late yet are due (epoch ms), for {@link useDeadlineClock}. */
export function openDeadlines(assignments: Deadline[]) {
  const due = assignments.flatMap((assignment) =>
    assignment.status === "PENDING" && !assignment.overdue && assignment.dueAt
      ? [new Date(assignment.dueAt).getTime()]
      : [],
  )
  return [...new Set(due.filter((at) => !Number.isNaN(at)))].sort((left, right) => left - right)
}

/**
 * F53: an open "When needed" job someone asked for with "Needs doing" before it was late. That gives
 * it 12 hours, or less when its own deadline is sooner (the server's `deadlineFromFlag`). Until that
 * deadline every screen labels it "Needs doing" in amber; after it, it is "Overdue" in coral like
 * any other late chore.
 */
export function isNeedsDoingDue(
  assignment: Deadline & Pick<AssignmentDTO, "deadlineFromFlag">,
  now: number = Date.now(),
) {
  return (
    assignment.status === "PENDING" &&
    assignment.deadlineFromFlag === true &&
    !isPastDeadline(assignment, now)
  )
}

/** Asked for in time, but the deadline that gave has passed. */
export function isNeedsDoingLate(
  assignment: Deadline & Pick<AssignmentDTO, "deadlineFromFlag">,
  now: number = Date.now(),
) {
  return assignment.deadlineFromFlag === true && isPastDeadline(assignment, now)
}
