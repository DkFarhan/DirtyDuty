import type { AssignmentDTO } from "./chores"

/**
 * F53: an open "When needed" job whose deadline is the moment someone pressed "Needs doing". The
 * server decides it (`deadlineFromFlag`); it is still overdue for counts, sorting and every rule,
 * but every screen labels it "Needs doing" in amber instead of the coral "Overdue".
 */
export function isNeedsDoingDue(assignment: Pick<AssignmentDTO, "status" | "deadlineFromFlag">) {
  return assignment.status === "PENDING" && assignment.deadlineFromFlag === true
}
