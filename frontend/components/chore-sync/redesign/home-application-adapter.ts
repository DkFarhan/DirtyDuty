import { formatFullWeekdayDate, hourIn } from "@/lib/datetime"
import { firstName } from "@/lib/names"
import type { AssignmentDTO, HouseholdDashboard } from "@/lib/household/chores"
import { finishedLine } from "@/lib/progress/thanks"
import { cardRequestView } from "@/lib/household/requests"
import {
  feedbackFor,
  unplacedFeedbackError,
  type CardFeedback,
  type CardSurface,
} from "@/lib/household/card-feedback"
import {
  categoryWithRepeat,
  householdJobView,
  isHouseholdJob,
  isMyJobToday,
} from "@/lib/household/household-jobs"
import { markOverdue } from "@/lib/household/needs-doing"
import type { RequestItemView } from "@/lib/household/requests"
import { houseToday, jobsSummary, upcomingOwner, yoursToday } from "./home-today"
import { movedFromLabel } from "@/lib/household/occurrence-actions"
import { awayNote } from "@/lib/household/away"
import { stepsChip } from "@/lib/household/steps"
import { myWeeksLine, weekChip } from "@/lib/household/week-by-week"
import { showBasics } from "@/lib/household/basics"
import type { PushHealthState } from "@/lib/notifications/push-health"
import { assignmentAssigneeNames, assignmentDate, assignmentTime } from "../chore-card"
import {
  formatUpcomingDateLabel,
  getLocalDateKey,
  getUpcomingAssignments,
  getWeekSummaryMessage,
  getWeekSummaryState,
  groupAssignmentsByDate,
} from "../week-summary"
import type {
  HomeChoreViewModel,
  HomeYoursEntryViewModel,
  HomeScreenViewModel,
  HomeUpcomingGroupViewModel,
  HomeViewStatus,
} from "./home-screen-view"

export interface HomeApplicationViewModelInput {
  dashboard: HouseholdDashboard | null
  householdId: string | null
  householdName: string
  householdTimezone: string
  currentUserId: string
  displayName: string
  notificationCount: number
  status: HomeViewStatus
  errorMessage: string | null
  refreshError: string | null
  actionError: string | null
  notificationCountError: string | null
  /** The Board section could not be loaded. */
  boardError?: string | null
  completingIds: ReadonlySet<string>
  /** "Needs doing" requests in flight, by assignment id. */
  flaggingIds?: ReadonlySet<string>
  /** The result of the last card action, shown under that card. */
  cardFeedback?: CardFeedback | null
  pushHealth: PushHealthState
  now?: Date
  /** Start with the basics: whether the viewer may add chores, and the add request's state. */
  basics?: { canManage: boolean; adding: boolean; error: string | null }
  /** Hand-off and swap requests to the viewer; they go to the top of Yours today. */
  requests?: RequestItemView[]
  /** The request being answered, and the last answer's error by request id. */
  requestBusyId?: string | null
  requestError?: { requestId: string | null; message: string } | null
  /** Undo requests in flight, by assignment id. */
  undoingIds?: ReadonlySet<string>
}

function greetingFor(timeZone: string, date: Date) {
  const hour = hourIn(date, timeZone)
  const greeting = hour < 12 ? "Good morning" : hour < 17 ? "Good afternoon" : "Good evening"
  return `${greeting},`
}

function dateLabelFor(timeZone: string, date: Date) {
  return formatFullWeekdayDate(date, timeZone)
}

function pushNoticeFor(state: PushHealthState) {
  if (state.status !== "attention" || state.reason === "unsupported") return null
  const actionLabel =
    state.reason === "sync-required"
      ? "Sync this browser"
      : state.reason === "check-failed"
        ? "Retry check"
        : state.reason === "permission-denied"
          ? "View permission help"
          : "Restore notifications"
  const heading =
    state.reason === "permission-denied"
      ? "Notification permission is blocked"
      : state.reason === "check-failed"
        ? "Push status could not be checked"
        : "Notifications need attention"
  return { heading, message: state.message, actionLabel }
}

/**
 * What failed to load on Home, each part's message where it is shown. When Home itself can't load,
 * or more than one part failed, one message stands for all of them (its "Try again" loads each).
 */
function loadTroubles(
  input: HomeApplicationViewModelInput,
): Pick<
  HomeScreenViewModel,
  "refreshError" | "notificationCountError" | "boardError" | "pushNotice"
> {
  const checkFailed =
    input.pushHealth.status === "attention" && input.pushHealth.reason === "check-failed"
  // Something to do about notifications is no failed load: it always shows.
  const pushNotice = pushNoticeFor(input.pushHealth)
  // While Home loads it isn't known yet whether a part failed alone.
  if (input.status !== "loaded") return { pushNotice: checkFailed ? null : pushNotice }
  const failed = [
    input.refreshError,
    input.notificationCountError,
    input.boardError,
    checkFailed ? input.pushHealth.message : null,
  ].filter((message) => message != null)
  if (failed.length > 1) {
    return { refreshError: failed[0], pushNotice: checkFailed ? null : pushNotice }
  }
  return {
    refreshError: input.refreshError ?? undefined,
    notificationCountError: input.notificationCountError ?? undefined,
    boardError: input.boardError ?? undefined,
    pushNotice,
  }
}

function mapChore(
  assignment: AssignmentDTO,
  input: HomeApplicationViewModelInput,
  surface: CardSurface = "card",
): HomeChoreViewModel {
  const operationKey = `${input.householdId}:${assignment.id}`
  return {
    id: assignment.id,
    title: assignment.title,
    category: categoryWithRepeat(assignment),
    scheduledLabel: assignmentDate(assignment, input.householdTimezone),
    durationLabel:
      assignment.estimatedMinutes !== null && assignment.estimatedMinutes > 0
        ? `About ${assignment.estimatedMinutes} min`
        : undefined,
    assignedTo: assignmentAssigneeNames(assignment, input.currentUserId),
    status: assignment.status,
    // A flagged household job says who asked for it instead of a "moved" hint.
    movedFrom:
      assignment.flag && assignment.status === "PENDING"
        ? householdJobView(assignment, input.currentUserId, input.householdTimezone).flagLabel
        : movedFromLabel(assignment),
    awayNote: awayNote(assignment, input.currentUserId),
    weekChip: weekChip(assignment, input.currentUserId),
    steps: stepsChip(assignment),
    request: cardRequestView(assignment, input.currentUserId),
    // Its history is always there, whatever else the viewer may do.
    hasActions: true,
    completedBy: assignment.completedByDisplayName,
    overdue: assignment.overdue && assignment.status === "PENDING",
    canComplete:
      assignment.status === "PENDING" &&
      assignment.canComplete &&
      assignment.assignees.some((assignee) => assignee.userId === input.currentUserId),
    completing: input.completingIds.has(operationKey),
    feedback: feedbackFor(assignment, input.cardFeedback ?? null, surface),
    thanks: assignment.thanks ?? null,
    thanksDetail: thanksDetailFor(assignment, input.householdTimezone, input.now),
  }
}

/** "Washroom, done today on time" for the Thanks sheet. */
export function thanksDetailFor(assignment: AssignmentDTO, timeZone: string, now?: Date) {
  const lateFrom = assignment.lateFrom ?? assignment.dueAt
  const late =
    lateFrom && assignment.completedAt
      ? new Date(assignment.completedAt).getTime() > new Date(lateFrom).getTime()
      : assignment.completedAt
        ? false
        : null
  return finishedLine(assignment.title, assignment.completedAt, timeZone, late, now)
}

/**
 * The dashboard as the server would send it at {@link now}: a chore whose deadline has passed since
 * it loaded is overdue in every list, and the viewer's own joins their overdue ones.
 */
function dashboardAt(dashboard: HouseholdDashboard, viewerId: string, now: number) {
  const today = markOverdue(dashboard.today ?? [], now)
  const overdue = markOverdue(dashboard.overdue ?? [], now)
  const listed = new Set(overdue.map(({ id }) => id))
  const justLate = today.filter(
    (assignment) =>
      assignment.overdue &&
      assignment.status === "PENDING" &&
      !listed.has(assignment.id) &&
      assignment.assignees.some((assignee) => assignee.userId === viewerId),
  )
  return {
    ...dashboard,
    today,
    overdue: [...overdue, ...justLate],
    thisWeek: markOverdue(dashboard.thisWeek ?? [], now),
    householdJobs: dashboard.householdJobs && markOverdue(dashboard.householdJobs, now),
  }
}

export function createHomeApplicationViewModel(
  input: HomeApplicationViewModelInput,
): HomeScreenViewModel {
  const dashboard = input.dashboard
    ? dashboardAt(input.dashboard, input.currentUserId, (input.now ?? new Date()).getTime())
    : null
  const summary = dashboard?.weekSummary
  const date = input.now ?? new Date()
  const dateKey = getLocalDateKey(date, input.householdTimezone)
  const week = dashboard?.thisWeek ?? []
  const today = dashboard?.today ?? []
  const overdueAssignments = (dashboard?.overdue ?? []).filter(
    (assignment) =>
      assignment.overdue &&
      assignment.assignees.some((assignee) => assignee.userId === input.currentUserId),
  )
  // A skipped day is neither assigned work nor a miss.
  const personalWeek = week.filter(
    (assignment) =>
      assignment.status !== "SKIPPED" &&
      assignment.assignees.some((assignee) => assignee.userId === input.currentUserId),
  )
  const personalToday = today.filter((assignment) =>
    assignment.assignees.some((assignee) => assignee.userId === input.currentUserId),
  )
  // Assigned and Completed come from the server, which credits whoever completed a chore in the
  // week they did it (lists alone miss work done for others or ahead of its week).
  // "When needed" jobs count by the same rule as Yours today, so the summary never says you're
  // clear while Yours today lists one, nor the other way round.
  const jobsToday = (dashboard?.householdJobs ?? []).filter((assignment) =>
    isMyJobToday(assignment, input.currentUserId, input.householdTimezone, date.getTime()),
  )
  const scheduled = (assignment: AssignmentDTO) => !isHouseholdJob(assignment)
  const personalCounts = {
    assigned: dashboard?.personalWeek?.assignedCount ?? personalWeek.length,
    completed:
      dashboard?.personalWeek?.completedCount ??
      personalWeek.filter((assignment) => assignment.status === "COMPLETED").length,
    dueToday:
      personalToday.filter(
        (assignment) =>
          scheduled(assignment) && assignment.status === "PENDING" && !assignment.overdue,
      ).length + jobsToday.filter((assignment) => !assignment.overdue).length,
    overdue:
      overdueAssignments.filter(scheduled).length +
      jobsToday.filter((assignment) => assignment.overdue).length,
  }
  const personalState = getWeekSummaryState(personalCounts)
  const personalMessage = getWeekSummaryMessage(
    personalState,
    personalCounts,
    input.currentUserId,
    dateKey,
  )
  const now = date.getTime()
  const livingAlone = dashboard?.memberCount === 1
  const thanksDetail = (assignment: AssignmentDTO) =>
    thanksDetailFor(assignment, input.householdTimezone, input.now)
  const jobs = dashboard?.householdJobs ?? []
  const jobsDoneToday = dashboard?.jobsDoneToday ?? []
  const houseOverdue = dashboard?.houseOverdue ?? []
  const todayInput = {
    today,
    overdue: overdueAssignments,
    houseOverdue,
    jobs,
    jobsDoneToday,
    requests: input.requests ?? [],
    viewerId: input.currentUserId,
    viewerName: input.displayName,
    timeZone: input.householdTimezone,
    livingAlone,
    now,
    thanksDetail,
  }
  const byId = new Map<string, AssignmentDTO>()
  for (const assignment of [
    ...houseOverdue,
    ...jobsDoneToday,
    ...jobs,
    ...today,
    ...overdueAssignments,
  ]) {
    byId.set(assignment.id, assignment)
  }
  const yours = yoursToday(todayInput)
  const yoursEntries: HomeYoursEntryViewModel[] = yours.items.map((item) => {
    if (item.kind === "request") {
      return {
        ...item,
        busy: input.requestBusyId === item.id,
        error: input.requestError?.requestId === item.id ? input.requestError.message : null,
      }
    }
    const assignment = byId.get(item.id)!
    return {
      ...item,
      card: mapChore(assignment, input, item.surface),
      undoing: input.undoingIds?.has(item.id) ?? false,
    }
  })
  const yoursAssignments = yours.items.flatMap((item) =>
    item.kind === "chore" ? [{ surface: item.surface, assignment: byId.get(item.id)! }] : [],
  )
  const upcomingAssignments = getUpcomingAssignments(week, today, dateKey)
  const feedback = input.cardFeedback ?? null
  const upcomingGroups: HomeUpcomingGroupViewModel[] = groupAssignmentsByDate(
    upcomingAssignments,
  ).map((group) => ({
    dateLabel: formatUpcomingDateLabel(group.dateKey, dateKey),
    chores: group.assignments.map((assignment) => ({
      id: assignment.id,
      title: assignment.title,
      category: categoryWithRepeat(assignment),
      timeLabel: assignmentTime(assignment, input.householdTimezone) ?? "",
      skipped: assignment.status === "SKIPPED",
      movedFrom: movedFromLabel(assignment),
      awayNote: awayNote(assignment, input.currentUserId),
      weekChip: weekChip(assignment, input.currentUserId),
      steps: stepsChip(assignment),
      request: cardRequestView(assignment, input.currentUserId),
      // Its history is always there, whatever else the viewer may do.
      hasActions: true,
      feedback: feedbackFor(assignment, feedback, "card"),
      owner: upcomingOwner(assignment, input.currentUserId, livingAlone),
    })),
  }))
  const firstChore = dashboard ? showBasics(dashboard.hasChores) : false
  // A request error goes on its request; one with no request to sit on (a 409 that removed it, or
  // requestId null) goes in the notice above the sections, so it is never lost.
  const requestError = input.requestError ?? null
  const unplacedRequestError =
    requestError &&
    !yours.items.some((item) => item.kind === "request" && item.id === requestError.requestId)
      ? requestError.message
      : null

  return {
    status: input.status,
    errorMessage: input.errorMessage ?? undefined,
    ...loadTroubles(input),
    // A card action's result goes under its card; the banner only takes one no card can show.
    actionError:
      input.actionError ??
      unplacedRequestError ??
      unplacedFeedbackError(
        [
          {
            surface: "card",
            assignments: [
              ...yoursAssignments
                .filter((entry) => entry.surface === "card")
                .map((entry) => entry.assignment),
              ...upcomingAssignments,
            ],
          },
          {
            surface: "job",
            assignments: yoursAssignments
              .filter((entry) => entry.surface === "job")
              .map((entry) => entry.assignment),
          },
        ],
        feedback,
      ) ??
      undefined,
    displayName: firstName(input.displayName),
    greeting: greetingFor(input.householdTimezone, date),
    dateLabel: dateLabelFor(input.householdTimezone, date),
    householdName: input.householdName,
    notificationCount: input.notificationCount,
    householdWeek: {
      completedCount: summary?.completedCount ?? 0,
      totalCount: summary?.totalCount ?? 0,
    },
    personalWeek: {
      title: personalMessage.title,
      message: personalMessage.body,
      completedCount: personalCounts.completed,
      assignedCount: personalCounts.assigned,
      dueTodayCount: personalCounts.dueToday,
      overdueCount: personalCounts.overdue,
    },
    yoursToday: { label: yours.label, allDone: yours.allDone, items: yoursEntries },
    houseToday: houseToday(todayInput),
    jobsSummary: jobsSummary(todayInput),
    upcomingDateLabel: upcomingGroups[0]?.dateLabel ?? "COMING UP THIS WEEK",
    upcomingChores: upcomingGroups.flatMap((group) => group.chores),
    upcomingGroups,
    flaggingIds: [...(input.flaggingIds ?? [])],
    myWeeks: myWeeksLine(dashboard?.myWeeks),
    firstChore,
    basics: firstChore ? (input.basics ?? { canManage: false, adding: false, error: null }) : null,
  }
}
