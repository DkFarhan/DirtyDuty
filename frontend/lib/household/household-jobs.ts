import { firstName } from "@/lib/names"
import {
  dayKeyIn,
  dueClockTime,
  formatClockTime,
  formatWeekdayDate,
  formatWeekdayShort,
} from "@/lib/datetime"
import { finishedLine, type ThanksSummary } from "@/lib/progress/thanks"
import type { CardFeedbackView } from "./card-feedback"
import { stepsChip, type StepsChipView } from "./steps"
import { cardRequestView, type CardRequestView } from "./requests"
import type { AssignmentDTO } from "./chores"
import { describeChoreSchedule, shortRepeatLabel } from "./recurrence"
import { awayNote } from "./away"
import { isNeedsDoingDue, isPastDeadline } from "./needs-doing"

/**
 * "When needed" chores ("household jobs"): what a card says about whose turn it is, when it was
 * last done, its next deadline and its "Needs doing" flag, for one viewer.
 */
export type HouseholdJobViewModel = {
  id: string
  title: string
  /** "2 of 5 steps" when the chore has a checklist (E12). */
  steps?: StepsChipView | null
  category: string
  /** "Your turn" or "Sam's turn". */
  turnLabel: string
  /** "Sam is away, so it skipped to you" when the turn moved for Away mode, else null. */
  awayNote: string | null
  /** Hand-off request chip and note (E11). */
  request?: CardRequestView
  /** The first letter of whose turn it is, for the avatar; null on your turn or nobody's. */
  turnInitial: string | null
  yourTurn: boolean
  /** "Last done 2 days ago by Sam", or "Not done yet". */
  lastDoneLabel: string
  /**
   * "Due by 8:00 PM today", "Due Sun by 8:00 PM", "Needs doing by 8:50 AM tomorrow" once asked for
   * and until that deadline, or null without a deadline.
   */
  deadlineLabel: string | null
  /** "You asked 5 min ago" or "Sam asked 5 min ago", or null. */
  flagLabel: string | null
  flagged: boolean
  /** When the open flag was raised (ISO), or null. */
  flaggedAt: string | null
  /** Past its deadline, shown in coral ("Was due …"). */
  overdue: boolean
  /** Asked for with "Needs doing" (F53) and not late: amber "Needs doing" instead of its deadline. */
  needsDoing: boolean
  /** "I did it" for anyone in the rotation who may complete it, else null. */
  completeLabel: string | null
  canFlag: boolean
  /**
   * The secondary button: "Needs doing", "Reminder sent" while the repeat window is open, or
   * "Remind again" after it. Null for whoever's turn it is and for viewers who can't flag.
   */
  reminder: JobReminderView | null
  hasActions: boolean
  /** The result of the last action taken from this card. */
  feedback?: CardFeedbackView
  /** Thanks on the last completion (Progress phase 7). */
  thanks?: ThanksSummary | null
  /** "Bins, done yesterday", for the sticker sheet. */
  thanksDetail?: string
}

/**
 * How long after a flag nobody can flag the job again. Mirrors the backend's
 * OccurrenceService.FLAG_REPEAT_WINDOW; keep the two in step.
 */
export const FLAG_REPEAT_WINDOW_MS = 2 * 60 * 60 * 1000

/** How long "Needs doing" gives. Mirrors the backend's OccurrenceService.NEEDS_DOING_TIME. */
const NEEDS_DOING_TIME_MS = 12 * 60 * 60 * 1000

export type JobReminderView =
  | { state: "needs-doing" }
  | {
      state: "reminder-sent"
      /** When the window ends (epoch ms). */
      remindAgainAt: number
      /** "You can remind again at 3:07 AM", in the household's time zone. */
      remindAgainLabel: string
    }
  | { state: "remind-again" }

function clockTime(at: number, timeZone: string) {
  return formatClockTime(at, timeZone)
}

/** The secondary button for a viewer who may flag, from when the job was last flagged. */
export function jobReminder(
  flaggedAt: string | null,
  timeZone: string,
  now: number = Date.now(),
): JobReminderView {
  const flagged = flaggedAt ? new Date(flaggedAt).getTime() : Number.NaN
  if (Number.isNaN(flagged)) return { state: "needs-doing" }
  const remindAgainAt = flagged + FLAG_REPEAT_WINDOW_MS
  if (now >= remindAgainAt) return { state: "remind-again" }
  return {
    state: "reminder-sent",
    remindAgainAt,
    remindAgainLabel: `You can remind again at ${clockTime(remindAgainAt, timeZone)}`,
  }
}

/**
 * The card message for a failed "Needs doing". The server's 409 ("Already flagged at 3:10 PM.")
 * reads as "Already asked at 3:10 PM." to match the card's wording.
 */
export function flagErrorWording(message: string) {
  const repeat = /^Already flagged at (.+)$/.exec(message)
  return repeat ? `Already asked at ${repeat[1]}` : message
}

export function isHouseholdJob(assignment: AssignmentDTO) {
  return assignment.kind === "AS_NEEDED"
}

function isOpen(assignment: AssignmentDTO) {
  return assignment.status === "PENDING"
}

/** Whose turn it is on an open job, falling back to the first assignee. */
export function jobTurn(assignment: AssignmentDTO) {
  return assignment.turn ?? assignment.assignees[0] ?? null
}

export function isViewersTurn(assignment: AssignmentDTO, viewerId: string) {
  return jobTurn(assignment)?.userId === viewerId
}

/** Rounded "how long ago", in plain words: "just now", "10 min ago", "2 days ago". */
export function timeAgo(iso: string, now: number = Date.now()) {
  const then = new Date(iso).getTime()
  if (Number.isNaN(then)) return ""
  const minutes = Math.max(0, Math.round((now - then) / 60_000))
  if (minutes < 1) return "just now"
  if (minutes < 60) return `${minutes} min ago`
  const hours = Math.round(minutes / 60)
  if (hours < 24) return hours === 1 ? "1 hour ago" : `${hours} hours ago`
  const days = Math.round(hours / 24)
  if (days === 1) return "yesterday"
  if (days < 14) return `${days} days ago`
  const weeks = Math.round(days / 7)
  return `${weeks} weeks ago`
}

/** The day {@link days} after a "2026-12-04" key. */
function laterDay(key: string, days: number) {
  const [year, month, day] = key.split("-").map(Number)
  return new Date(Date.UTC(year, month - 1, day + days)).toISOString().slice(0, 10)
}

/**
 * When a chore is due, for "Due …" lines: "by 6:00 PM today", "by 6:00 PM tomorrow", "Sun, Nov 16
 * by 6:00 PM". A "When needed" job within the coming week gives the weekday alone: "Fri by 8:49 PM".
 * Without a time (none was set) it is just the day: "today", "tomorrow", "by Wed" within the coming
 * week, "by Wed, Dec 16" further out, and "Mon, Dec 14" once the day has passed.
 */
export function deadlineWords(
  iso: string,
  timeZone: string,
  now: number = Date.now(),
  kind?: string | null,
) {
  const due = new Date(iso)
  if (Number.isNaN(due.getTime())) return ""
  const dueDay = dayKeyIn(due, timeZone)
  const today = dayKeyIn(now, timeZone)
  const tomorrow = laterDay(today, 1)
  const thisWeek = dueDay > today && dueDay <= laterDay(today, 6)
  const time = dueClockTime(due, timeZone, kind)
  if (time) {
    if (dueDay === today) return `by ${time} today`
    if (dueDay === tomorrow) return `by ${time} tomorrow`
    const day =
      kind === "AS_NEEDED" && thisWeek
        ? formatWeekdayShort(due, timeZone)
        : formatWeekdayDate(due, timeZone)
    return `${day} by ${time}`
  }
  if (dueDay === today) return "today"
  if (dueDay === tomorrow) return "tomorrow"
  if (dueDay < today) return formatWeekdayDate(due, timeZone)
  if (thisWeek) return `by ${formatWeekdayShort(due, timeZone)}`
  return `by ${formatWeekdayDate(due, timeZone)}`
}

/** "Needs doing by 8:50 AM tomorrow": a job asked for, and until when (F53). */
export function needsDoingLabel(
  assignment: Pick<AssignmentDTO, "dueAt" | "kind"> & Partial<Pick<AssignmentDTO, "flag">>,
  timeZone: string,
  now: number = Date.now(),
) {
  if (!assignment.dueAt) return "Needs doing"
  // Asked at 11:59 AM: a real 11:59 PM, not the end of a day without a time.
  const twelveHours =
    assignment.flag &&
    Date.parse(assignment.dueAt) - Date.parse(assignment.flag.at) === NEEDS_DOING_TIME_MS
  const kind = twelveHours ? "CALENDAR" : assignment.kind
  return `Needs doing ${deadlineWords(assignment.dueAt, timeZone, now, kind)}`
}

/** "Maya asked 5 min ago", "You asked just now"; null when nobody has. */
export function askedLabel(
  assignment: Pick<AssignmentDTO, "flag">,
  viewerId: string,
  now: number = Date.now(),
) {
  const flag = assignment.flag
  if (!flag) return null
  const who = flag.byUserId === viewerId ? "You" : firstName(flag.byDisplayName)
  return `${who} asked ${timeAgo(flag.at, now)}`
}

/**
 * The one rule for when an open "When needed" job on the viewer's turn is part of their day: its
 * deadline day is today in the household's time zone, someone tapped "Needs doing" (also when that
 * gives until tomorrow), or it is overdue. Until then it only waits in "Household jobs", and
 * without a deadline it is never due before someone asks. Home's summary line, "Due today", "N
 * left", "Yours today" and "Household jobs" all follow this.
 */
export function isMyJobToday(
  assignment: AssignmentDTO,
  viewerId: string,
  timeZone: string,
  now: number = Date.now(),
) {
  return (
    isHouseholdJob(assignment) &&
    assignment.status === "PENDING" &&
    isViewersTurn(assignment, viewerId) &&
    (Boolean(assignment.flag) ||
      isPastDeadline(assignment, now) ||
      (assignment.dueAt !== null &&
        dayKeyIn(assignment.dueAt, timeZone) === dayKeyIn(now, timeZone)))
  )
}

export function householdJobView(
  assignment: AssignmentDTO,
  viewerId: string,
  timeZone: string,
  now: number = Date.now(),
): HouseholdJobViewModel {
  const open = isOpen(assignment)
  const turn = jobTurn(assignment)
  const yourTurn = turn?.userId === viewerId
  const flag = open ? (assignment.flag ?? null) : null
  const lastDone = assignment.lastDone ?? null
  const byName = (userId: string, name: string) => (userId === viewerId ? "you" : firstName(name))
  const needsDoing = isNeedsDoingDue(assignment, now)
  const overdue = isPastDeadline(assignment, now)
  const canFlag = open && Boolean(assignment.actions?.canFlag)
  const turnName = turn ? firstName(turn.displayName) : null
  return {
    id: assignment.id,
    title: assignment.title,
    steps: stepsChip(assignment),
    category: assignment.categoryName ?? "Household job",
    turnLabel: !turn ? "Nobody's turn yet" : yourTurn ? "Your turn" : `${turnName}'s turn`,
    awayNote: awayNote(assignment, viewerId),
    request: cardRequestView(assignment, viewerId),
    turnInitial: turnName && !yourTurn ? turnName.charAt(0).toUpperCase() : null,
    yourTurn,
    lastDoneLabel: lastDone
      ? `Last done ${timeAgo(lastDone.at, now)} by ${byName(lastDone.byUserId, lastDone.byDisplayName)}`
      : "Not done yet",
    deadlineLabel: needsDoing
      ? needsDoingLabel(assignment, timeZone, now)
      : open && assignment.dueAt
        ? `${overdue ? "Was due" : "Due"} ${deadlineWords(assignment.dueAt, timeZone, now, assignment.kind)}`
        : null,
    flagLabel: open ? askedLabel(assignment, viewerId, now) : null,
    flagged: Boolean(flag),
    flaggedAt: flag?.at ?? null,
    overdue,
    needsDoing,
    completeLabel: open && assignment.canComplete ? "I did it" : null,
    canFlag,
    // Whoever's turn it is never asks themselves; the backend allows one flag per window.
    reminder: canFlag && !yourTurn ? jobReminder(flag?.at ?? null, timeZone, now) : null,
    // Its history is always there, whatever else the viewer may do.
    hasActions: true,
    thanks: lastDone?.thanks ?? null,
    thanksDetail: lastDone
      ? finishedLine(assignment.title, lastDone.at, timeZone, null, new Date(now))
      : undefined,
  }
}

/** The job as it will look once the viewer's "Needs doing" lands, for an optimistic update. */
export function optimisticFlag(
  assignment: AssignmentDTO,
  viewer: { userId: string; displayName: string },
  now: number = Date.now(),
): AssignmentDTO {
  const at = new Date(now).toISOString()
  // Only a "When needed" job gets a deadline, never a later one than it had, and one already late
  // stays late. One asked for before keeps the deadline that gave. A reminder leaves a scheduled
  // chore's alone.
  const due = assignment.dueAt ? new Date(assignment.dueAt).getTime() : Number.POSITIVE_INFINITY
  const asked = assignment.kind === "AS_NEEDED" && due > now
  const limit = now + NEEDS_DOING_TIME_MS
  return {
    ...assignment,
    flag: { at, byUserId: viewer.userId, byDisplayName: viewer.displayName },
    dueAt:
      asked && !assignment.deadlineFromFlag && limit < due
        ? new Date(limit).toISOString()
        : assignment.dueAt,
    // It reads "Needs doing" at once, as the server will say (F53).
    deadlineFromFlag: asked || assignment.deadlineFromFlag,
  }
}

/**
 * The "Who did it?" header's second line: "Kitchen · every day" for a calendar chore that repeats
 * (as in Figma 594:134), the category with its interval for an "After it's done" chore, else the
 * category alone.
 */
export function categoryWithShortRepeat(assignment: AssignmentDTO) {
  const repeat = assignment.kind === "CALENDAR" ? shortRepeatLabel(assignment.recurrenceRule) : null
  return repeat
    ? `${assignment.categoryName ?? "Chore"} · ${repeat}`
    : categoryWithRepeat(assignment)
}

/** "Kitchen · Every 3 days after it's done" for an "After it's done" chore, else the category. */
export function categoryWithRepeat(assignment: AssignmentDTO) {
  const category = assignment.categoryName ?? "Chore"
  if (assignment.kind !== "AFTER_COMPLETION" || !assignment.repeat) return category
  return `${category} · ${describeChoreSchedule({
    kind: "AFTER_COMPLETION",
    intervalCount: assignment.repeat.intervalCount,
    intervalUnit: assignment.repeat.intervalUnit,
  })}`
}
