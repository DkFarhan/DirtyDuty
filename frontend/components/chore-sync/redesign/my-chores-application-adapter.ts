import { dayKeyIn, formatClockTime, formatWeekdayDate } from "@/lib/datetime"
import { thanksDetailFor } from "./home-application-adapter"
import { categoryIcon as categoryEmoji, type AssignmentDTO } from "@/lib/household/chores"
import { cardRequestView } from "@/lib/household/requests"
import {
  feedbackFor,
  unplacedFeedbackError,
  type CardFeedback,
} from "@/lib/household/card-feedback"
import { doneByLine } from "@/lib/household/credits"
import { categoryWithRepeat, isHouseholdJob, isViewersTurn } from "@/lib/household/household-jobs"
import type { CardSurface } from "@/lib/household/card-feedback"
import { markOverdue } from "@/lib/household/needs-doing"
import { movedFromLabel } from "@/lib/household/occurrence-actions"
import { weekChip } from "@/lib/household/week-by-week"
import { stepsChip } from "@/lib/household/steps"
import { showBasics } from "@/lib/household/basics"
import { assignmentAssigneeNames, assignmentDate } from "../chore-card"
import { firstName, yoursChore, type HomeStatusTone } from "./home-today"
import type { HomeChoreViewModel } from "./home-screen-view"
import type {
  MyChoreCardViewModel,
  MyChoreCategoryIcon,
  MyChoreCompletedViewModel,
  MyChoresCompletedGroup,
  MyChoresViewModel,
  MyChoresViewStatus,
} from "./my-chores-screen-view"

export interface MyChoresApplicationViewModelInput {
  upcoming: AssignmentDTO[]
  completed: AssignmentDTO[]
  currentUserId: string
  householdName: string
  householdTimezone: string
  householdId: string | null
  completingIds: ReadonlySet<string>
  /** "Needs doing" requests in flight, by assignment id. */
  flaggingIds?: ReadonlySet<string>
  /** The result of the last card action, shown under that card. */
  cardFeedback?: CardFeedback | null
  /** Whether the household has any chore; false shows Start with the basics. */
  hasChores?: boolean | null
  /**
   * The viewer's done chores in the open Progress week (the server's one credit rule, the same
   * number as Home and Progress); null until it loads.
   */
  weekDone?: number | null
  /** The count couldn't be refreshed after it may have changed: shown as unavailable. */
  weekDoneUnavailable?: boolean
  /** Start with the basics: whether the viewer may add chores, and the add request's state. */
  basics?: { canManage: boolean; adding: boolean; error: string | null }
  /** The viewer's name, for a completion the server sent without who did it. */
  currentUserName?: string
  /** The clock (epoch ms); Date.now() when absent. */
  now?: number
  status: MyChoresViewStatus
  errorMessage: string | null
  refreshError: string | null
  actionError: string | null
}

function categoryIconFor(icon: string | null): MyChoreCategoryIcon {
  switch (categoryEmoji(icon)) {
    case "🗑️":
    case "♻️":
    case "🚮":
      return 2
    case "🧺":
    case "🌀":
      return 3
    case "🍽️":
    case "🧽":
    case "🪣":
      return 4
    case "🛁":
    case "🫧":
      return 6
    case "🪴":
    case "🌳":
    case "🛒":
    case "🥕":
    case "🐶":
    case "🧸":
    case "🚗":
    case "🏠":
      return 5
    default:
      return 1
  }
}

function durationLabel(assignment: AssignmentDTO) {
  return assignment.estimatedMinutes !== null && assignment.estimatedMinutes > 0
    ? `About ${assignment.estimatedMinutes} min`
    : undefined
}

/** "2026-12-04" for an instant, in the household's time zone. */
function dayKey(at: number, timeZone: string) {
  return dayKeyIn(at, timeZone)
}

/** The calendar day before a "2026-12-04" key, so DST and late-evening clocks don't shift it. */
function previousDayKey(key: string) {
  const [year, month, day] = key.split("-").map(Number)
  return new Date(Date.UTC(year, month - 1, day - 1)).toISOString().slice(0, 10)
}

function clockTime(iso: string | null, timeZone: string) {
  if (!iso) return null
  const at = new Date(iso)
  if (Number.isNaN(at.getTime())) return null
  return formatClockTime(at, timeZone)
}

/** "with Sam", "with Sam & Ali", "with 3 others": who else is on it. */
function withOthers(assignment: AssignmentDTO, viewerId: string) {
  const others = assignment.assignees
    .filter((assignee) => assignee.userId !== viewerId)
    .map((assignee) => firstName(assignee.displayName))
  if (others.length === 0) return null
  if (others.length > 2) return `with ${others.length} others`
  return `with ${others.join(" & ")}`
}

/**
 * The card's small neutral line (Figma 553:331): category · duration · with Sam · covering for Sam
 * · High priority · the week. The category is left out when the status line already says it.
 */
function detailLine(assignment: AssignmentDTO, viewerId: string, categoryInStatus: boolean) {
  const away =
    assignment.awayFrom && assignment.awayFrom.userId !== viewerId ? assignment.awayFrom : null
  const parts = [
    categoryInStatus ? null : assignment.categoryName,
    durationLabel(assignment),
    withOthers(assignment, viewerId),
    away ? `covering for ${firstName(away.displayName)}` : null,
    assignment.priority === "HIGH" || assignment.priority === "URGENT" ? "High priority" : null,
    weekChip(assignment, viewerId)?.text ?? null,
  ].filter((part): part is string => Boolean(part))
  return parts.length ? parts.join(" · ") : null
}

function cardViewModel(
  assignment: AssignmentDTO,
  input: MyChoresApplicationViewModelInput,
  surface: CardSurface,
): HomeChoreViewModel {
  const moved = movedFromLabel(assignment)
  return {
    id: assignment.id,
    title: assignment.title,
    category: categoryWithRepeat(assignment),
    scheduledLabel: assignmentDate(assignment, input.householdTimezone),
    durationLabel: durationLabel(assignment),
    assignedTo: assignmentAssigneeNames(assignment, input.currentUserId),
    status: assignment.status,
    // Mid-sentence on the status line: "Sat, Dec 5 · 6:00 PM · moved from Sat".
    movedFrom: moved ? moved.charAt(0).toLowerCase() + moved.slice(1) : null,
    // The away and week notes are part of the detail line here.
    awayNote: null,
    weekChip: null,
    steps: stepsChip(assignment),
    request: cardRequestView(assignment, input.currentUserId),
    // Its history is always there, whatever else the viewer may do.
    hasActions: true,
    overdue: assignment.overdue && assignment.status === "PENDING",
    canComplete:
      assignment.status === "PENDING" &&
      assignment.canComplete &&
      assignment.assignees.some((assignee) => assignee.userId === input.currentUserId),
    completing: input.completingIds.has(`${input.householdId}:${assignment.id}`),
    feedback: feedbackFor(assignment, input.cardFeedback ?? null, surface),
  }
}

/**
 * One of the viewer's chores as the Home chore card (Figma 525:73). Due now (overdue, a job on
 * their turn, due today) keeps Home's status and the filled "I did it"; a later day is "Upcoming"
 * (its date, an outline "I did it"); a cancelled day is quiet.
 */
function cardEntry(
  assignment: AssignmentDTO,
  input: MyChoresApplicationViewModelInput,
  surface: CardSurface,
  now: number,
): MyChoreCardViewModel {
  const timeZone = input.householdTimezone
  const base = yoursChore(
    assignment,
    {
      viewerId: input.currentUserId,
      timeZone,
      now,
      thanksDetail: (item) => thanksDetailFor(item, timeZone),
    },
    surface,
  )
  const job = isHouseholdJob(assignment)
  const today = dayKey(now, timeZone)
  const day = assignment.scheduledFor.slice(0, 10)
  let tone: HomeStatusTone = base.tone
  let statusText = base.statusText
  if (assignment.status === "CANCELLED") {
    tone = "cancelled"
    statusText = `Cancelled · was ${assignmentDate({ ...assignment, dueAt: null }, timeZone)}`
  } else if (assignment.status === "COMPLETED") {
    tone = "cancelled"
    statusText = base.doneLabel ?? "Done"
  } else if (!job && base.tone === "due" && day > today) {
    tone = "upcoming"
    statusText = assignmentDate(assignment, timeZone)
  }
  return {
    ...base,
    tone,
    statusText,
    // A job keeps "Last done … by …" with its Thank pill; a chore gets its detail line.
    detail: job ? base.detail : detailLine(assignment, input.currentUserId, tone === "due"),
    card: cardViewModel(assignment, input, surface),
    undoing: false,
  }
}

/** "Today", "Yesterday", "Tue, Dec 1": a Completed group's day, household time. */
function dayLabel(key: string, today: string, yesterday: string) {
  if (key === today) return "Today"
  if (key === yesterday) return "Yesterday"
  return formatWeekdayDate(key)
}

function mapCompleted(
  assignment: AssignmentDTO,
  input: MyChoresApplicationViewModelInput,
): MyChoreCompletedViewModel {
  const viewerId = input.currentUserId
  const completing = input.completingIds.has(`${input.householdId}:${assignment.id}`)
  const time = clockTime(assignment.completedAt, input.householdTimezone)
  const byViewer =
    completing ||
    (assignment.completedByUserId
      ? assignment.completedByUserId === viewerId
      : Boolean(input.currentUserName) &&
        assignment.completedByDisplayName === input.currentUserName)
  const others = assignment.assignees.filter((assignee) => assignee.userId !== viewerId)
  const theirs = assignment.assignees.length > 0 && others.length === assignment.assignees.length
  const together = doneByLine(assignment, viewerId)
  let sub: string
  if (completing) sub = "Completing…"
  // Done together ("Who did it?"): "Done by you and Ben · 9:40 PM", "Done by Farhan and you".
  else if (together) sub = `${together}${time ? ` · ${time}` : ""}`
  else if (!byViewer)
    // The viewer's own chore, done by a housemate: never "Completed by <your own name>".
    sub = `${firstName(assignment.completedByDisplayName ?? "Someone")} did it for you${
      time ? ` · ${time}` : ""
    }`
  else if (theirs)
    sub = `Done${time ? ` ${time}` : ""} · for ${others
      .map((assignee) => firstName(assignee.displayName))
      .join(" & ")}`
  else sub = [`Done${time ? ` ${time}` : ""}`, assignment.categoryName].filter(Boolean).join(" · ")
  return {
    id: assignment.id,
    title: assignment.title,
    categoryIcon: categoryIconFor(assignment.categoryIcon),
    sub,
    completing,
    thanks: assignment.thanks ?? null,
    thanksDetail: thanksDetailFor(assignment, input.householdTimezone),
  }
}

/** Completed, newest first, in day groups (household time). */
function completedGroups(
  completed: MyChoreCompletedViewModel[],
  assignments: AssignmentDTO[],
  timeZone: string,
  now: number,
): MyChoresCompletedGroup[] {
  const today = dayKey(now, timeZone)
  const yesterday = previousDayKey(today)
  const byId = new Map(assignments.map((assignment) => [assignment.id, assignment]))
  const when = (id: string) => {
    const assignment = byId.get(id)
    const at = assignment?.completedAt ? new Date(assignment.completedAt).getTime() : Number.NaN
    return Number.isNaN(at) ? now : at
  }
  const groups = new Map<string, MyChoreCompletedViewModel[]>()
  for (const chore of [...completed].sort((left, right) => when(right.id) - when(left.id))) {
    const key = dayKey(when(chore.id), timeZone)
    groups.set(key, [...(groups.get(key) ?? []), chore])
  }
  return [...groups.entries()]
    .sort(([left], [right]) => (left < right ? 1 : left > right ? -1 : 0))
    .map(([key, chores]) => ({ key, label: dayLabel(key, today, yesterday), chores }))
}

/** When an overdue chore was due (epoch ms); without a time, the start of its day. */
function lateSince(assignment: AssignmentDTO) {
  return new Date(assignment.dueAt ?? assignment.scheduledFor).getTime()
}

export function createMyChoresApplicationViewModel(
  input: MyChoresApplicationViewModelInput,
): MyChoresViewModel {
  const now = input.now ?? Date.now()
  // Late by the clock, not only when the list loaded.
  const open = markOverdue(input.upcoming, now)
  // "When needed" jobs: only those on the viewer's turn (the rest wait on someone else, on Home),
  // flagged ones first.
  const jobAssignments = open
    .filter(
      (assignment) =>
        isHouseholdJob(assignment) &&
        assignment.status === "PENDING" &&
        isViewersTurn(assignment, input.currentUserId),
    )
    .sort((left, right) => Number(Boolean(right.flag)) - Number(Boolean(left.flag)))
  // My Chores lists what is still to do; a skipped day is not.
  const toDo = open.filter(
    (assignment) => assignment.status !== "SKIPPED" && !isHouseholdJob(assignment),
  )
  // Every overdue one is under "Needs attention", jobs too, the oldest first: the same chores that
  // Home shows as overdue. The other lists have only what isn't.
  const isLate = (assignment: AssignmentDTO) =>
    assignment.status === "PENDING" && assignment.overdue
  const overdue = [...toDo, ...jobAssignments]
    .filter(isLate)
    .sort((left, right) => lateSince(left) - lateSince(right))
  const upcoming = toDo.filter((assignment) => !isLate(assignment))
  const jobs = jobAssignments.filter((assignment) => !isLate(assignment))
  const completedChores = input.completed.map((assignment) => mapCompleted(assignment, input))
  const completingIds = [...input.completingIds]
    .filter((key) => key.startsWith(`${input.householdId}:`))
    .map((key) => key.slice(`${input.householdId}:`.length))

  return {
    householdName: input.householdName,
    status: input.status,
    errorMessage: input.errorMessage ?? undefined,
    refreshError: input.refreshError ?? undefined,
    // A card action's result goes under its card; the banner only takes one no card can show.
    actionError:
      input.actionError ??
      unplacedFeedbackError(
        [
          { surface: "card", assignments: toDo },
          { surface: "job", assignments: jobAssignments },
        ],
        input.cardFeedback ?? null,
      ) ??
      undefined,
    attentionChores: overdue.map((assignment) =>
      cardEntry(assignment, input, isHouseholdJob(assignment) ? "job" : "card", now),
    ),
    upcomingChores: upcoming.map((assignment) => cardEntry(assignment, input, "card", now)),
    householdJobs: jobs.map((assignment) => cardEntry(assignment, input, "job", now)),
    flaggingIds: [...(input.flaggingIds ?? [])],
    completedChores,
    completedGroups: completedGroups(
      completedChores,
      input.completed,
      input.householdTimezone,
      now,
    ),
    completedHeading: `${input.completed.length} ${
      input.completed.length === 1 ? "thing" : "things"
    }, taken care of.`,
    completingIds,
    weekDoneCount: input.weekDone ?? null,
    weekDoneUnavailable: input.weekDoneUnavailable ?? false,
    basics: showBasics(input.hasChores)
      ? (input.basics ?? { canManage: false, adding: false, error: null })
      : null,
  }
}
