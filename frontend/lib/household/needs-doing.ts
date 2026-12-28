import type { AssignmentDTO } from "./chores"

/**
 * F53: an open "When needed" job someone asked for with "Needs doing" before it was late. That gives
 * it 24 hours, or less when its own deadline is sooner. The server decides it (`deadlineFromFlag`);
 * every screen labels it "Needs doing" in amber from the tap on, also past that deadline, instead of
 * the coral "Overdue".
 */
export function isNeedsDoingDue(assignment: Pick<AssignmentDTO, "status" | "deadlineFromFlag">) {
  return assignment.status === "PENDING" && assignment.deadlineFromFlag === true
}
