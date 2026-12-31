import type { ThanksSummary } from "@/lib/progress/thanks"
import { api } from "@/lib/auth/api"

export type ChorePriority = "LOW" | "NORMAL" | "HIGH" | "URGENT"
export type AssignmentStrategy = "FIXED" | "ROUND_ROBIN" | "RANDOM" | "BALANCED"
/**
 * How a chore repeats. CALENDAR follows its recurrence rule (one-time chores included).
 * AFTER_COMPLETION is due an interval after it was last done. AS_NEEDED is done by anyone in the
 * rotation when needed, with an optional "at least every N days" deadline.
 */
export type ScheduleKind = "CALENDAR" | "AFTER_COMPLETION" | "AS_NEEDED"
export type IntervalUnit = "DAY" | "WEEK"

/**
 * A member's counted and done chores in the open Progress week: whoever is credited did it; an
 * assignee someone else did it for in time isn't counted.
 */
export type PersonalWeek = {
  assignedCount: number
  completedCount: number
}

export type ChoreCategory = {
  id: string
  name: string
  iconKey: string
  sortOrder: number
  createdAt: string
  /** Non-archived chores that use this category. */
  choreCount: number
}

export type ChoreCategoryRequest = { name: string; iconKey: string }

type ChoreMemberOption = {
  userId: string
  displayName: string
}

export type ChoreManagementOptions = {
  categories: ChoreCategory[]
  activeMembers: ChoreMemberOption[]
  /** The reminder level a new chore starts with (E13). Absent from older responses. */
  defaultReminderMode?: ReminderMode
}

/**
 * A chore's reminder level (E13): Off, Light, Standard, Full or Intense. CUSTOM is stored by the
 * server but can't be chosen.
 */
export type ReminderMode = "OFF" | "FRIENDLY" | "STANDARD" | "AGGRESSIVE" | "INTENSE" | "CUSTOM"

type ChoreSchedule = {
  /** Null for "After it's done" and "When needed" chores. */
  recurrenceRule: string | null
  timezone: string
  startsOn: string
  endsOn: string | null
  dueTime: string | null
  assignmentStrategy: AssignmentStrategy
  peopleNeeded: number
  fixedAssigneeUserId: string | null
  participantUserIds: string[]
  active: boolean
  /** Absent from older responses, which are always CALENDAR. */
  kind?: ScheduleKind
  intervalCount?: number | null
  intervalUnit?: IntervalUnit | null
  /** "Do at least every N days", or null when that deadline is off. */
  backstopDays?: number | null
  /** The people are every member, including people who join later. Absent from older responses. */
  everyone?: boolean | null
  /** Week by week: each person has it for this many weeks; null for other chores. */
  rotationWeeks?: number | null
  /**
   * Everyone who did it has left: it is paused until an owner or admin chooses who does it.
   * Absent from older responses.
   */
  needsSomeone?: boolean
}

export type Chore = {
  id: string
  householdId: string
  categoryId: string | null
  title: string
  description: string | null
  defaultPriority: ChorePriority
  difficulty: number
  estimatedMinutes: number | null
  requiresVerification: boolean
  active: boolean
  archivedAt: string | null
  createdAt: string
  updatedAt: string
  schedule: ChoreSchedule | null
  /** The chore's optional checklist, in order (E12). Absent from older responses. */
  steps?: ChoreStep[]
  /** Its reminder level (E13). Absent from older responses. */
  reminderMode?: ReminderMode
  /** The version an edit is based on; sent back with the edit (409 when someone saved since). */
  version?: number
}

/** One step of a chore's checklist (E12). */
type ChoreStep = { id: string; text: string }

/** The checklist on one occurrence (E12). */
type AssignmentSteps = {
  total: number
  ticked: number
  /** The viewer may tick: its assignees, or anyone in the rotation for When needed. */
  canTick: boolean
  /** Every step with its tick while it's to do; null once done (only the counts are kept). */
  items: AssignmentStepItem[] | null
}

export type AssignmentStepItem = {
  id: string
  text: string
  ticked: boolean
  /** Who ticked it; userId is null once they have left ("Former member"). */
  tickedBy: { userId: string | null; displayName: string } | null
  tickedAt: string | null
}

export type ChoreRequest = {
  title: string
  description: string | null
  categoryId: string | null
  defaultPriority: ChorePriority
  difficulty: number
  estimatedMinutes: number | null
  requiresVerification: boolean
  /** {@link ChoreSchedule.everyone}: every member, now and later (participantUserIds sets a rotation's order). */
  schedule: Omit<ChoreSchedule, "active" | "needsSomeone"> & { backstopEnabled?: boolean | null }
  /**
   * The whole checklist in order; an existing step keeps its id (and its ticks). Leaving it out
   * keeps the chore's steps as they are.
   */
  steps?: { id: string | null; text: string }[]
  /** The reminder level (E13); left out, a new chore takes the household default. */
  reminderMode?: ReminderMode
  /** Edits only: the {@link Chore.version} the form loaded. */
  version?: number
}

export type AssignmentDTO = {
  id: string
  householdId: string
  choreId: string
  categoryName: string | null
  categoryIcon: string | null
  title: string
  scheduledFor: string
  dueAt: string | null
  /** Finishing it after this is late: its deadline, or the one it missed before it was moved. */
  lateFrom?: string | null
  status: "PENDING" | "COMPLETED" | "CANCELLED" | "SKIPPED"
  priority: ChorePriority
  difficulty: number
  estimatedMinutes: number | null
  assignees: { userId: string; displayName: string }[]
  canComplete: boolean
  completedAt: string | null
  completedByDisplayName: string | null
  /** Who completed it, on a COMPLETED occurrence. */
  completedByUserId?: string | null
  overdue: boolean
  /**
   * An open "When needed" job someone asked for with "Needs doing" before it was late (F53): label
   * it "Needs doing" until its deadline (see isNeedsDoingDue).
   */
  deadlineFromFlag?: boolean
  /**
   * That tap gave its deadline's time, so 11:59 PM is a real time and not the end of a day without
   * one. Absent from an older server.
   */
  dueTimeFromFlag?: boolean
  /** The day it was originally due, when it has been moved to another day. */
  originalDate?: string | null
  /** Moved to another day or time. */
  moved?: boolean
  /** Given to other people for this day only. */
  reassigned?: boolean
  /** What the viewer may do with this occurrence, decided by the server. */
  actions?: OccurrenceActions
  /** The chore's kind when this occurrence was created; absent means CALENDAR. */
  kind?: ScheduleKind
  /** Whose turn the open occurrence is ("After it's done" and "When needed"). */
  turn?: { userId: string; displayName: string } | null
  /** Whose slot this covers because they're away (Away mode). */
  awayFrom?: { userId: string; displayName: string } | null
  /** Hand-off and swap requests (E11) for this viewer. */
  requests?: AssignmentRequests | null
  /** Week by week: whose period this is in, and its last day (YYYY-MM-DD). */
  week?: { owner: { userId: string; displayName: string }; until: string } | null
  /** The latest completion before this one. */
  lastDone?: {
    at: string
    byUserId: string
    byDisplayName: string
    completionId?: string | null
    /** That completion's thanks while Progress is on (the household job card). */
    thanks?: ThanksSummary | null
  } | null
  /**
   * "Needs doing" on an open "When needed" occurrence, or "Remind" on a housemate's chore due
   * today: who pressed it and when (one every two hours per chore).
   */
  flag?: { at: string; byUserId: string; byDisplayName: string } | null
  /** A calendar chore's repeat rule (RRULE), for its short label; null for other kinds. */
  recurrenceRule?: string | null
  repeat?: {
    intervalCount: number | null
    intervalUnit: IntervalUnit | null
    backstopDays: number | null
    /** "HH:mm" or null. */
    dueTime: string | null
  } | null
  /** The chore's checklist on this occurrence (E12); absent or null when it has none. */
  steps?: AssignmentSteps | null
  /** The chore's reminder level (E13). */
  reminderMode?: ReminderMode
  /** Thanks on a COMPLETED occurrence while Progress is on (phase 7). */
  thanks?: ThanksSummary | null
  /** Everyone a COMPLETED occurrence is credited to, whoever marked it first (C-b). */
  credited?: { userId: string; displayName: string }[]
  /** Assignees of a pending shared turn away on its due date ("Who did it?" leaves them out). */
  awayAssigneeIds?: string[]
}

/**
 * Hand-off and swap requests on one occurrence, for the viewer: whether they may ask someone to
 * take it ("Pass my turn" for a When needed chore) or offer a swap, the open request it is in, and
 * the note an accepted one left ("Taken over from Farhan", "Swapped with Rubayet").
 */
export type AssignmentRequests = {
  canAsk: boolean
  canSwap: boolean
  passTurn: boolean
  open: {
    id: string
    type: "HANDOFF" | "SWAP"
    mine: boolean
    /** Who it was asked of; null for anyone. */
    waitingFor: { userId: string; displayName: string } | null
    requester: { userId: string; displayName: string }
  } | null
  note: { type: "TAKEN_OVER" | "SWAPPED"; with: { userId: string; displayName: string } } | null
}

export type OccurrenceActions = {
  canMove: boolean
  canSkip: boolean
  canUnskip: boolean
  canReassign: boolean
  /** First day the viewer may move it to (YYYY-MM-DD). */
  moveEarliest: string | null
  /** Last day the viewer may move it to, or null for no limit. */
  moveLatest: string | null
  maxAssignees: number
  /**
   * "Needs doing": any member, on an open "When needed" occurrence. "Remind": a housemate's other
   * chore, open, due today or overdue.
   */
  canFlag?: boolean
  /** Undo "I did it": whoever did it, until midnight household time that day. */
  canUndo?: boolean
}

export type HouseholdDashboard = {
  weekSummary: {
    completedCount: number
    totalCount: number
    completionPercentage: number
  }
  /**
   * The viewer's line of the open Progress week, by the one credit rule (the same numbers as
   * Progress and Household member stats). Absent from older responses.
   */
  personalWeek?: PersonalWeek
  today: AssignmentDTO[]
  thisWeek: AssignmentDTO[]
  overdue: AssignmentDTO[]
  /** Open "When needed" chores, for every member. Absent from older responses. */
  householdJobs?: AssignmentDTO[]
  /** Week by week chores the viewer has this period. Absent from older responses. */
  myWeeks?: MyWeek[]
  /** Whether the household has any chore (active or paused). Absent from older responses. */
  hasChores?: boolean
  /** "When needed" occurrences the viewer finished today (keeps their Undo). Absent from older responses. */
  jobsDoneToday?: AssignmentDTO[]
  /** Active members; 1 means the viewer lives alone. Absent from older responses. */
  memberCount?: number
  /**
   * Housemates' open chores past their deadline, from any day (not the viewer's, not When needed
   * jobs). Absent from older responses.
   */
  houseOverdue?: AssignmentDTO[]
}

/** A Week by week chore the viewer has until {@link until}; {@link next} takes over after. */
export type MyWeek = {
  choreId: string
  title: string
  categoryName: string | null
  until: string
  next: { userId: string; displayName: string } | null
}

export { categoryIcon, DEFAULT_CATEGORY_ICON } from "./category-icons"

export function householdPath(householdId: string) {
  return `/api/households/${encodeURIComponent(householdId)}`
}

export const choreApi = {
  options: (householdId: string) =>
    api.get<ChoreManagementOptions>(`${householdPath(householdId)}/chore-management-options`),
  list: (householdId: string) => api.get<Chore[]>(`${householdPath(householdId)}/chores`),
  get: (householdId: string, choreId: string) =>
    api.get<Chore>(`${householdPath(householdId)}/chores/${encodeURIComponent(choreId)}`),
  create: (householdId: string, request: ChoreRequest) =>
    api.post<Chore>(`${householdPath(householdId)}/chores`, request),
  /**
   * Whether the household has any chore (active or paused), and the viewer's open Progress week
   * (My Chores' Done count); any member.
   */
  status: (householdId: string) =>
    api.get<{ hasChores: boolean; personalWeek?: PersonalWeek }>(
      `${householdPath(householdId)}/chore-status`,
    ),
  /** Several chores at once, all or none (owners and admins). */
  createBatch: (householdId: string, chores: ChoreRequest[]) =>
    api.post<Chore[]>(`${householdPath(householdId)}/chores/batch`, { chores }),
  update: (householdId: string, choreId: string, request: ChoreRequest) =>
    api.put<Chore>(`${householdPath(householdId)}/chores/${encodeURIComponent(choreId)}`, request),
  pause: (householdId: string, choreId: string) =>
    api.post<Chore>(`${householdPath(householdId)}/chores/${encodeURIComponent(choreId)}/pause`),
  activate: (householdId: string, choreId: string) =>
    api.post<Chore>(`${householdPath(householdId)}/chores/${encodeURIComponent(choreId)}/activate`),
  archive: (householdId: string, choreId: string) =>
    api.post<Chore>(`${householdPath(householdId)}/chores/${encodeURIComponent(choreId)}/archive`),
  dashboard: (householdId: string) =>
    api.get<HouseholdDashboard>(`${householdPath(householdId)}/dashboard`),
  /** One occurrence as the viewer sees it, with the actions they may take. */
  occurrence: (householdId: string, assignmentId: string) =>
    api.get<AssignmentDTO>(
      `${householdPath(householdId)}/assignments/${encodeURIComponent(assignmentId)}`,
    ),
  myChores: (householdId: string, status: "UPCOMING" | "COMPLETED") =>
    api.get<AssignmentDTO[]>(`${householdPath(householdId)}/my-chores?status=${status}`),
  /**
   * "I did it". `creditedUserIds` ("Who did it?") names everyone who did a shared turn, the
   * viewer included; without it only the viewer is credited.
   */
  complete: (householdId: string, assignmentId: string, creditedUserIds?: string[]) =>
    api.post<AssignmentDTO>(
      `${householdPath(householdId)}/assignments/${encodeURIComponent(assignmentId)}/complete`,
      creditedUserIds ? { creditedUserIds } : undefined,
    ),
  /** Undoes "I did it" (the person who did it, until midnight household time). */
  uncomplete: (householdId: string, assignmentId: string) =>
    api.post<AssignmentDTO>(
      `${householdPath(householdId)}/assignments/${encodeURIComponent(assignmentId)}/uncomplete`,
    ),
  move: (householdId: string, assignmentId: string, date: string, time: string | null) =>
    api.post<AssignmentDTO>(
      `${householdPath(householdId)}/assignments/${encodeURIComponent(assignmentId)}/move`,
      { date, time },
    ),
  skip: (householdId: string, assignmentId: string) =>
    api.post<AssignmentDTO>(
      `${householdPath(householdId)}/assignments/${encodeURIComponent(assignmentId)}/skip`,
    ),
  unskip: (householdId: string, assignmentId: string) =>
    api.post<AssignmentDTO>(
      `${householdPath(householdId)}/assignments/${encodeURIComponent(assignmentId)}/unskip`,
    ),
  flag: (householdId: string, assignmentId: string) =>
    api.post<AssignmentDTO>(
      `${householdPath(householdId)}/assignments/${encodeURIComponent(assignmentId)}/flag`,
    ),
  /** Ticks or unticks one checklist step (E12). */
  tickStep: (householdId: string, assignmentId: string, stepId: string, ticked: boolean) =>
    api.put<AssignmentDTO>(
      `${householdPath(householdId)}/assignments/${encodeURIComponent(assignmentId)}/steps/${encodeURIComponent(stepId)}`,
      { ticked },
    ),
  reassign: (householdId: string, assignmentId: string, userIds: string[]) =>
    api.put<AssignmentDTO>(
      `${householdPath(householdId)}/assignments/${encodeURIComponent(assignmentId)}/assignees`,
      { userIds },
    ),
}

export const categoryApi = {
  list: (householdId: string) =>
    api.get<ChoreCategory[]>(`${householdPath(householdId)}/chore-categories`),
  create: (householdId: string, request: ChoreCategoryRequest) =>
    api.post<ChoreCategory>(`${householdPath(householdId)}/chore-categories`, request),
  update: (householdId: string, categoryId: string, request: ChoreCategoryRequest) =>
    api.put<ChoreCategory>(
      `${householdPath(householdId)}/chore-categories/${encodeURIComponent(categoryId)}`,
      request,
    ),
  reorder: (householdId: string, categoryIds: string[]) =>
    api.put<ChoreCategory[]>(`${householdPath(householdId)}/chore-categories/order`, {
      categoryIds,
    }),
  remove: (householdId: string, categoryId: string) =>
    api.delete<void>(
      `${householdPath(householdId)}/chore-categories/${encodeURIComponent(categoryId)}`,
    ),
}
