import type { AssignmentDTO } from "@/lib/household/chores"
import type { CardSurface } from "@/lib/household/card-feedback"
import {
  categoryWithRepeat,
  deadlineWords,
  isViewersTurn,
  jobReminder,
  jobTurn,
  timeAgo,
  type JobReminderView,
} from "@/lib/household/household-jobs"
import type { RequestItemView } from "@/lib/household/requests"
import type { ThanksSummary } from "@/lib/progress/thanks"
import { assignmentDate, assignmentTime } from "../chore-card"

/**
 * Home's chore sections (Figma 539:925 / 544:2): Yours today, The house today, the collapsed
 * Household jobs row, and the owner shown on Up next.
 */

export type HomeStatusTone = "due" | "overdue" | "asked"

/** A chore of the viewer's today: a full card while open, a slim done line once done. */
export interface HomeYoursChore {
  kind: "chore"
  id: string
  surface: CardSurface
  title: string
  tone: HomeStatusTone
  /** "Due 6:00 PM · Kitchen", "Overdue · was due Wed, Dec 2", "Sam reminded you 5 min ago". */
  statusText: string
  /** Small neutral extra: "Last done 2 days ago by Sam", "Covering for Sam". */
  detail: string | null
  done: boolean
  /** "Done 9:40 AM" / "Done just now" / "Done by Sam 9:40 AM". */
  doneLabel: string | null
  canUndo: boolean
  /** Ordering only: when it's due (epoch ms), Infinity without a time. */
  dueAt: number
}

/** A hand-off or swap someone asked the viewer for: amber, Take it / Not this time. */
export interface HomeYoursRequest {
  kind: "request"
  id: string
  title: string
  tone: "asked"
  statusText: string
  detail: string
  acceptLabel: string
}

export type HomeYoursItem = HomeYoursChore | HomeYoursRequest

export interface HomeYoursToday {
  /** "2 LEFT", "ALL DONE", "0 LEFT". */
  label: string
  items: HomeYoursItem[]
  allDone: boolean
}

/** One housemate's chore today, or one household job in the opened jobs list. */
export interface HomeHouseRow {
  id: string
  surface: CardSurface
  title: string
  initial: string
  ownerId: string | null
  /** "Matthew · reminded 1h", "Maya · done 11:20 AM", "Kazi's turn". */
  whoLine: string
  state: "due" | "overdue" | "done"
  /** "7:00 PM", "Overdue 2h", "Waiting 2d"; empty for done rows (the Thank pill goes there). */
  meta: string
  thanks: ThanksSummary | null
  thanksDetail: string
  canUndo: boolean
}

export interface HomeHouseToday {
  /** "1 OF 3 DONE", or "" when nobody has anything. */
  label: string
  rows: HomeHouseRow[]
}

export interface HomeJobsSummary {
  /** Open jobs that aren't already in Yours today. */
  count: number
  /** "3 WAITING". */
  label: string
  /** "3 waiting · Bins (Kazi)": whose turn the first one is. */
  line: string
  /** Every open job, for the opened list. */
  rows: HomeHouseRow[]
}

/** Up next: "You" for the viewer's own, else first names; null for someone living alone. */
export interface HomeUpcomingOwner {
  label: string
  mine: boolean
}

export interface HomeTodayInput {
  today: AssignmentDTO[]
  overdue: AssignmentDTO[]
  /** Housemates' open chores past their deadline from earlier days (the dashboard's houseOverdue). */
  houseOverdue?: AssignmentDTO[]
  jobs: AssignmentDTO[]
  jobsDoneToday: AssignmentDTO[]
  requests: RequestItemView[]
  viewerId: string
  /** Done lines say "Done 9:40 AM" for the viewer's own and "Done by Sam 9:40 AM" otherwise. */
  viewerName?: string
  timeZone: string
  livingAlone: boolean
  now: number
  thanksDetail: (assignment: AssignmentDTO) => string
}

export function firstName(name: string) {
  return name.trim().split(/\s+/)[0] || name.trim() || "Someone"
}

function initialOf(name: string) {
  return (name.trim()[0] ?? "?").toUpperCase()
}

function isMine(assignment: AssignmentDTO, viewerId: string) {
  return assignment.assignees.some((assignee) => assignee.userId === viewerId)
}

function clock(iso: string | null | undefined, timeZone: string) {
  if (!iso) return null
  const at = new Date(iso)
  if (Number.isNaN(at.getTime())) return null
  try {
    return new Intl.DateTimeFormat("en-US", {
      hour: "numeric",
      minute: "2-digit",
      timeZone,
    }).format(at)
  } catch {
    return null
  }
}

/** "2h", "45m", "3d": how long since {@link iso}. */
export function shortSince(iso: string, now: number) {
  const then = new Date(iso).getTime()
  if (Number.isNaN(then)) return ""
  const minutes = Math.max(1, Math.round((now - then) / 60_000))
  if (minutes < 60) return `${minutes}m`
  const hours = Math.round(minutes / 60)
  if (hours < 24) return `${hours}h`
  return `${Math.round(hours / 24)}d`
}

function dueMillis(assignment: AssignmentDTO) {
  const due = assignment.dueAt ? new Date(assignment.dueAt).getTime() : Number.NaN
  return Number.isNaN(due) ? Number.POSITIVE_INFINITY : due
}

/** Someone else asked for it ("Needs doing") or reminded the viewer about it. */
function askedBySomeoneElse(assignment: AssignmentDTO, viewerId: string) {
  return assignment.status === "PENDING" && assignment.flag && assignment.flag.byUserId !== viewerId
    ? assignment.flag
    : null
}

function isOverdue(assignment: AssignmentDTO, now: number) {
  if (assignment.status !== "PENDING") return false
  if (assignment.overdue) return true
  return dueMillis(assignment) < now
}

function doneLabel(assignment: AssignmentDTO, byViewer: boolean, timeZone: string, now: number) {
  const by =
    !byViewer && assignment.completedByDisplayName
      ? ` by ${firstName(assignment.completedByDisplayName)}`
      : ""
  const at = assignment.completedAt ? new Date(assignment.completedAt).getTime() : Number.NaN
  if (!by && !Number.isNaN(at) && now - at < 60_000) return "Done just now"
  const time = clock(assignment.completedAt, timeZone)
  return `Done${by}${time ? ` ${time}` : ""}`
}

function yoursChore(
  assignment: AssignmentDTO,
  input: HomeTodayInput,
  surface: CardSurface,
): HomeYoursChore {
  const { viewerId, timeZone, now } = input
  const job = assignment.kind === "AS_NEEDED"
  const category = job
    ? (assignment.categoryName ?? "Household job")
    : categoryWithRepeat(assignment)
  const asked = askedBySomeoneElse(assignment, viewerId)
  const overdue = isOverdue(assignment, now)
  const done = assignment.status === "COMPLETED" || assignment.status === "SKIPPED"
  let tone: HomeStatusTone = "due"
  let statusText: string
  if (asked) {
    tone = "asked"
    statusText = job
      ? `${firstName(asked.byDisplayName)} asked ${timeAgo(asked.at, now)}`
      : `${firstName(asked.byDisplayName)} reminded you ${timeAgo(asked.at, now)}`
  } else if (overdue) {
    tone = "overdue"
    statusText = `Overdue · was due ${
      job && assignment.dueAt
        ? deadlineWords(assignment.dueAt, timeZone, now).replace(/^by /, "")
        : assignmentDate(assignment, timeZone)
    }`
  } else if (job) {
    statusText = assignment.dueAt
      ? `Due ${deadlineWords(assignment.dueAt, timeZone, now)} · ${category}`
      : `When needed · ${category}`
  } else {
    const time = assignmentTime(assignment, timeZone)
    statusText = `Due ${time ?? "today"} · ${category}`
  }
  const lastDone = job && assignment.lastDone ? assignment.lastDone : null
  const covering =
    assignment.awayFrom && assignment.awayFrom.userId !== viewerId
      ? `Covering for ${firstName(assignment.awayFrom.displayName)}`
      : null
  return {
    kind: "chore",
    id: assignment.id,
    surface,
    title: assignment.title,
    tone,
    statusText,
    detail:
      covering ??
      (lastDone
        ? `Last done ${timeAgo(lastDone.at, now)} by ${
            lastDone.byUserId === viewerId ? "you" : firstName(lastDone.byDisplayName)
          }`
        : null),
    done,
    doneLabel:
      assignment.status === "SKIPPED"
        ? "Skipped"
        : done
          ? doneLabel(
              assignment,
              Boolean(assignment.actions?.canUndo) ||
                (input.viewerName !== undefined &&
                  assignment.completedByDisplayName === input.viewerName),
              timeZone,
              now,
            )
          : null,
    canUndo: done && Boolean(assignment.actions?.canUndo),
    dueAt: dueMillis(assignment),
  }
}

function rank(item: HomeYoursItem) {
  if (item.kind === "request" || item.tone === "asked")
    return item.kind === "chore" && item.done ? 3 : 0
  if (item.done) return 3
  return item.tone === "overdue" ? 1 : 2
}

/**
 * Yours today: the viewer's chores due today or overdue, "When needed" jobs on their turn, and
 * requests to them. Waiting on you first, then overdue, then by due time, then done.
 */
export function yoursToday(input: HomeTodayInput): HomeYoursToday {
  const seen = new Set<string>()
  const items: HomeYoursItem[] = []
  const add = (assignment: AssignmentDTO, surface: CardSurface) => {
    if (seen.has(assignment.id)) return
    seen.add(assignment.id)
    items.push(yoursChore(assignment, input, surface))
  }
  for (const assignment of input.overdue) {
    if (assignment.status === "PENDING" && isMine(assignment, input.viewerId))
      add(assignment, "card")
  }
  for (const assignment of input.today) {
    if (assignment.kind === "AS_NEEDED") continue
    if (assignment.status === "PENDING" && isMine(assignment, input.viewerId)) {
      add(assignment, "card")
    } else if (
      (assignment.status === "COMPLETED" &&
        (isMine(assignment, input.viewerId) || assignment.actions?.canUndo)) ||
      (assignment.status === "SKIPPED" && isMine(assignment, input.viewerId))
    ) {
      add(assignment, "card")
    }
  }
  for (const assignment of input.jobs) {
    // A completed job only shows here between the viewer's "I did it" and the next refresh.
    if (
      (assignment.status === "PENDING" && isViewersTurn(assignment, input.viewerId)) ||
      assignment.status === "COMPLETED"
    ) {
      add(assignment, "job")
    }
  }
  for (const assignment of input.jobsDoneToday) {
    if (assignment.status === "COMPLETED") add(assignment, "job")
  }
  for (const request of input.requests) {
    items.push({
      kind: "request",
      id: request.id,
      title: request.title,
      tone: "asked",
      statusText:
        request.type === "SWAP"
          ? `${firstName(request.name)} wants to swap`
          : `${firstName(request.name)} asked you to take it`,
      detail: request.detail,
      acceptLabel: request.acceptLabel,
    })
  }
  const order = items
    .map((item, index) => ({ item, index }))
    .sort((left, right) => {
      const byRank = rank(left.item) - rank(right.item)
      if (byRank !== 0) return byRank
      const leftDue = left.item.kind === "chore" ? left.item.dueAt : Number.POSITIVE_INFINITY
      const rightDue = right.item.kind === "chore" ? right.item.dueAt : Number.POSITIVE_INFINITY
      if (leftDue !== rightDue) return leftDue < rightDue ? -1 : 1
      return left.index - right.index
    })
    .map(({ item }) => item)
  const left = order.filter((item) => item.kind === "request" || !item.done).length
  const allDone = left === 0 && order.length > 0
  return { label: allDone ? "ALL DONE" : `${left} LEFT`, items: order, allDone }
}

function ownerNames(assignment: AssignmentDTO) {
  return assignment.assignees.map((assignee) => firstName(assignee.displayName)).join(", ")
}

/**
 * The house today: every other member's chores due today, and their open ones overdue from earlier
 * days, one row each (overdue, then by time, then done). Null for someone living alone.
 */
export function houseToday(input: HomeTodayInput): HomeHouseToday | null {
  if (input.livingAlone) return null
  const { viewerId, timeZone, now } = input
  const listed = new Set(input.today.map((assignment) => assignment.id))
  const earlier = (input.houseOverdue ?? []).filter((assignment) => {
    if (listed.has(assignment.id) || assignment.status !== "PENDING") return false
    listed.add(assignment.id)
    return true
  })
  const rows = [...input.today, ...earlier]
    .filter(
      (assignment) =>
        assignment.kind !== "AS_NEEDED" &&
        (assignment.status === "PENDING" || assignment.status === "COMPLETED") &&
        assignment.assignees.length > 0 &&
        !isMine(assignment, viewerId) &&
        !(assignment.status === "COMPLETED" && assignment.actions?.canUndo),
    )
    .map((assignment): { row: HomeHouseRow; order: number; due: number } => {
      const done = assignment.status === "COMPLETED"
      const overdue = isOverdue(assignment, now)
      const owner = assignment.assignees[0]
      const flag = assignment.status === "PENDING" ? assignment.flag : null
      const doneBy =
        done && assignment.completedByDisplayName
          ? firstName(assignment.completedByDisplayName)
          : null
      const names = ownerNames(assignment)
      const whoLine = done
        ? `${doneBy && doneBy !== firstName(owner.displayName) ? `${names} · done by ${doneBy}` : `${names} · done`}${
            clock(assignment.completedAt, timeZone)
              ? ` ${clock(assignment.completedAt, timeZone)}`
              : ""
          }`
        : assignment.awayFrom
          ? `${firstName(assignment.awayFrom.displayName)} away · ${names} covers`
          : flag
            ? `${names} · reminded ${shortSince(flag.at, now)}`
            : names
      const row: HomeHouseRow = {
        id: assignment.id,
        surface: "card",
        title: assignment.title,
        initial: initialOf(owner.displayName),
        ownerId: owner.userId,
        whoLine,
        state: done ? "done" : overdue ? "overdue" : "due",
        meta: done
          ? ""
          : overdue
            ? assignment.dueAt
              ? `Overdue ${shortSince(assignment.dueAt, now)}`
              : "Overdue"
            : (assignmentTime(assignment, timeZone) ?? "Today"),
        thanks: assignment.thanks ?? null,
        thanksDetail: input.thanksDetail(assignment),
        canUndo: false,
      }
      return { row, order: done ? 2 : overdue ? 0 : 1, due: dueMillis(assignment) }
    })
    .sort(
      (left, right) =>
        left.order - right.order || (left.due < right.due ? -1 : left.due > right.due ? 1 : 0),
    )
    .map(({ row }) => row)
  const done = rows.filter((row) => row.state === "done").length
  return { label: rows.length ? `${done} OF ${rows.length} DONE` : "", rows }
}

/** The jobs list's right side: "Asked 1h" when someone asked, else how long it has waited. */
function jobRow(assignment: AssignmentDTO, input: HomeTodayInput): HomeHouseRow {
  const { viewerId, now } = input
  const turn = jobTurn(assignment)
  const yourTurn = turn?.userId === viewerId
  const flag = assignment.flag ?? null
  const since = flag?.at ?? assignment.lastDone?.at ?? null
  return {
    id: assignment.id,
    surface: "job",
    title: assignment.title,
    initial: turn ? initialOf(turn.displayName) : "?",
    ownerId: turn?.userId ?? null,
    whoLine: !turn
      ? "Nobody's turn yet"
      : yourTurn
        ? "Your turn"
        : `${firstName(turn.displayName)}'s turn`,
    state: assignment.overdue ? "overdue" : "due",
    meta: flag
      ? `Asked ${shortSince(flag.at, now)}`
      : since
        ? `Waiting ${shortSince(since, now)}`
        : "Waiting",
    thanks: null,
    thanksDetail: assignment.title,
    canUndo: false,
  }
}

/** One collapsed row for the open jobs that aren't already in Yours today; null when none wait. */
export function jobsSummary(input: HomeTodayInput): HomeJobsSummary | null {
  const open = input.jobs.filter((assignment) => assignment.status === "PENDING")
  const waiting = open.filter((assignment) => !isViewersTurn(assignment, input.viewerId))
  if (waiting.length === 0) return null
  const first = waiting[0]
  const turn = jobTurn(first)
  const whose = !turn ? "nobody's turn" : firstName(turn.displayName)
  return {
    count: waiting.length,
    label: `${waiting.length} WAITING`,
    line: `${waiting.length} waiting · ${first.title} (${whose})`,
    rows: open.map((assignment) => jobRow(assignment, input)),
  }
}

export function upcomingOwner(
  assignment: AssignmentDTO,
  viewerId: string,
  livingAlone: boolean,
): HomeUpcomingOwner | null {
  if (livingAlone || assignment.assignees.length === 0) return null
  if (isMine(assignment, viewerId)) return { label: "You", mine: true }
  return { label: ownerNames(assignment), mine: false }
}

/** The sheet for a housemate's chore or a household job (Figma 531:375). */
export interface HousemateSheetView {
  id: string
  surface: CardSurface
  title: string
  initial: string
  ownerId: string | null
  /** "Matthew's turn" / "Matthew's chore". */
  whose: string
  /** "When needed · turns rotate" / "Kitchen · Every week". */
  sub: string
  tone: "due" | "overdue"
  /** "Overdue · was due Wed 10:57 PM" / "Due 7:00 PM today". */
  statusText: string
  /** "Last done Sun by Kazi" with its thanks, for a job that has been done before. */
  lastDone: { label: string; thanks: ThanksSummary | null; detail: string } | null
  canComplete: boolean
  /** "Remind Matthew", or null when the viewer can't remind anyone. */
  remindLabel: string | null
  reminder: JobReminderView | null
  /** The footnote under the buttons. */
  footnote: string | null
}

export function housemateSheetView(
  assignment: AssignmentDTO,
  viewerId: string,
  timeZone: string,
  now: number,
  thanksDetail: (assignment: AssignmentDTO) => string,
): HousemateSheetView {
  const job = assignment.kind === "AS_NEEDED"
  const owner = job ? jobTurn(assignment) : (assignment.assignees[0] ?? null)
  const ownerName = owner ? firstName(owner.displayName) : null
  const yours = owner?.userId === viewerId
  const overdue = isOverdue(assignment, now)
  const due = assignment.dueAt ? deadlineWords(assignment.dueAt, timeZone, now) : null
  const canRemind = Boolean(assignment.actions?.canFlag) && !yours && Boolean(ownerName)
  const reminder = canRemind ? jobReminder(assignment.flag?.at ?? null, timeZone, now) : null
  const lastDone = assignment.lastDone ?? null
  let footnote: string | null = null
  if (reminder?.state === "reminder-sent") footnote = `${reminder.remindAgainLabel}.`
  else if (reminder?.state === "remind-again" && assignment.flag)
    footnote = `Your last reminder was ${timeAgo(assignment.flag.at, now)}.`
  else if (reminder) footnote = `Sends ${ownerName} a push. One reminder every 2 hours.`
  return {
    id: assignment.id,
    surface: job ? "job" : "card",
    title: assignment.title,
    initial: owner ? initialOf(owner.displayName) : "?",
    ownerId: owner?.userId ?? null,
    whose: !owner
      ? "Nobody's turn yet"
      : yours
        ? "Your turn"
        : `${ownerName}'s ${job ? "turn" : "chore"}`,
    sub: job ? "When needed · turns rotate" : categoryWithRepeat(assignment),
    tone: overdue ? "overdue" : "due",
    statusText: overdue
      ? `Overdue · was due ${due ? due.replace(/^by /, "") : assignmentDate(assignment, timeZone)}`
      : due
        ? `Due ${due}`
        : job
          ? "Whenever it's needed"
          : "Due today",
    lastDone: lastDone
      ? {
          label: `Last done ${timeAgo(lastDone.at, now)} by ${
            lastDone.byUserId === viewerId ? "you" : firstName(lastDone.byDisplayName)
          }`,
          thanks: lastDone.thanks ?? null,
          detail: thanksDetail(assignment),
        }
      : null,
    canComplete: assignment.status === "PENDING" && assignment.canComplete,
    remindLabel: canRemind ? `Remind ${ownerName}` : null,
    reminder,
    footnote,
  }
}
