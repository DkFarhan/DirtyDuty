import type { AssignmentDTO } from "./chores"

/** Someone on a turn, as the API sends them. */
export type CreditPerson = { userId: string; displayName: string }

function firstName(name: string) {
  return name.trim().split(/\s+/)[0] || name
}

/**
 * Who "Who did it?" offers for this turn, the viewer first: its assignees who aren't away on its
 * due date. Null when there's nothing to ask: the turn isn't open, the viewer isn't on it (a
 * When-needed helper), or nobody else is left to include. Then "I did it" completes at once.
 */
export function whoDidItOffer(assignment: AssignmentDTO, viewerId: string): CreditPerson[] | null {
  if (assignment.status !== "PENDING") return null
  const viewer = assignment.assignees.find((person) => person.userId === viewerId)
  if (!viewer) return null
  const away = new Set(assignment.awayAssigneeIds ?? [])
  const others = assignment.assignees.filter(
    (person) => person.userId !== viewerId && !away.has(person.userId),
  )
  return others.length > 0 ? [viewer, ...others] : null
}

/**
 * Everyone a completion is credited to, in words for this viewer: the person who marked it first,
 * then the viewer. "you and Ben", "you, Ben and Sam", "you and 3 others"; a co-doer sees "Farhan
 * and you" ("Farhan, you and 2 others"). Null for a completion credited to one person (the usual
 * "Done" lines apply).
 */
export function creditedNames(
  credited: CreditPerson[] | null | undefined,
  viewerId: string,
): string | null {
  if (!credited || credited.length < 2) return null
  const [marker, ...rest] = credited
  const viewer = rest.find((person) => person.userId === viewerId)
  const ordered = [marker, ...(viewer ? [viewer] : []), ...rest.filter((p) => p !== viewer)]
  const names = ordered.map((person) =>
    person.userId === viewerId ? "you" : firstName(person.displayName),
  )
  if (names.length === 2) return `${names[0]} and ${names[1]}`
  if (names.length === 3) return `${names[0]}, ${names[1]} and ${names[2]}`
  // A co-doer keeps "you" in it: "Farhan, you and 2 others".
  if (viewer) return `${names[0]}, you and ${names.length - 2} others`
  return `${names[0]} and ${names.length - 1} others`
}

/** "Done by you and Ben", or null for a completion credited to one person. */
export function doneByLine(assignment: AssignmentDTO, viewerId: string): string | null {
  const names = creditedNames(assignment.credited, viewerId)
  return names ? `Done by ${names}` : null
}

/** The Undo toast: "Dishes · done by you and Ben" when done together, else "Marked done". */
export function undoToastMessage(assignment: AssignmentDTO, viewerId: string): string {
  const names = creditedNames(assignment.credited, viewerId)
  return names ? `${assignment.title} · done by ${names}` : "Marked done"
}
