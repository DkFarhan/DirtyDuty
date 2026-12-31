import { formatClockTime } from "@/lib/datetime"
import { doneByLine } from "@/lib/household/credits"
import type { AssignmentDTO } from "@/lib/household/chores"
import type { CardSurface } from "@/lib/household/card-feedback"
import {
  askedLabel,
  categoryWithRepeat,
  deadlineWords,
  isMyJobToday,
  jobReminder,
  jobTurn,
  needsDoingLabel,
  timeAgo,
  type JobReminderView,
} from "@/lib/household/household-jobs"
import { isNeedsDoingDue, isPastDeadline } from "@/lib/household/needs-doing"
import type { RequestItemView } from "@/lib/household/requests"
import type { ThanksSummary } from "@/lib/progress/thanks"
import { assignmentDate, assignmentTime } from "../chore-card"

/**
 * Home's chore sections (Figma 539:925 / 544:2): Yours today, The house today, the collapsed
 * Household jobs row, and the owner shown on Up next.
 */

/**
 * Due now, overdue, asked by someone; on My Chores also a later day, or cancelled. "needs" (F53) is
 * a job the viewer asked for with "Needs doing", until its deadline: amber like "asked", but it sorts
 * as "overdue".
 */
export type HomeStatusTone = "due" | "overdue" | "needs" | "asked" | "upcoming" | "cancelled"

/** A chore of the viewer's today: a full card while open, a slim done line once done. */
export interface HomeYoursChore {
  kind: "chore"
  id: string
  surface: CardSurface
  title: string
  tone: HomeStatusTone
  /** "Due 6:00 PM · Kitchen", "Overdue · was due Wed, Dec 2", "Sam reminded you 5 min ago". */
  statusText: string
  /** Small neutral extra: "Last done 2 days ago by Sam", "Maya asked 5 min ago", "Covering for Sam". */
  detail: string | null
  /** A job's last completion: its Thank pill goes after "Last done … by …" (Figma 525:36). */
  lastDoneThanks?: { summary: ThanksSummary | null; detail: string } | null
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

type HomeYoursItem = HomeYoursChore | HomeYoursRequest

export interface HomeYoursToday {
  /** "2 LEFT", "ALL DONE", "0 LEFT". */
  label: string
  items: HomeYoursItem[]
  allDone: boolean
}

/** One person's face: their initial, coloured by the member colour system. */
interface HomeFace {
  userId: string | null
  initial: string
}

/**
 * Who a chore belongs to, as faces: one face, or two overlapping ones; with three or more people
 * the second carries a "+N" badge for the rest (Figma 525:104 / 551:1240).
 */
export interface HomeFaces {
  faces: HomeFace[]
  /** People beyond the two faces shown; 0 for one or two. */
  more: number
}

/** One housemate's chore today, or one household job in the opened jobs list. */
export interface HomeHouseRow {
  id: string
  surface: CardSurface
  title: string
  people: HomeFaces
  /** "Matthew · reminded 1h", "Matthew, Abubakar", "Shared by 5", "Kazi's turn". */
  whoLine: string
  /** "needs": a job asked for with "Needs doing" (F53), amber until its deadline. */
  state: "due" | "overdue" | "needs" | "done"
  /** "7:00 PM", "Overdue 2h"; empty for done rows (the Thank pill goes there). */
  meta: string
  thanks: ThanksSummary | null
  thanksDetail: string
  canUndo: boolean
}

export interface HomeHouseToday {
  /** "1 OF 3 DONE"; "2 OVERDUE" when it only lists earlier days' overdue chores; "" when empty. */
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

type Person = { userId: string; displayName: string }

/** Up to two faces, and how many more people share it. */
function facesFor(people: Person[]): HomeFaces {
  if (people.length === 0) return { faces: [{ userId: null, initial: "?" }], more: 0 }
  return {
    faces: people
      .slice(0, 2)
      .map((person) => ({ userId: person.userId, initial: initialOf(person.displayName) })),
    more: Math.max(0, people.length - 2),
  }
}

/** The house row's who: "Sam", "Matthew, Abubakar", "Shared by 5". */
function sharedNames(people: Person[]) {
  if (people.length > 2) return `Shared by ${people.length}`
  return people.map((person) => firstName(person.displayName)).join(", ")
}

function isMine(assignment: AssignmentDTO, viewerId: string) {
  return assignment.assignees.some((assignee) => assignee.userId === viewerId)
}

function clock(iso: string | null | undefined, timeZone: string) {
  if (!iso) return null
  const at = new Date(iso)
  if (Number.isNaN(at.getTime())) return null
  return formatClockTime(at, timeZone)
}

/** "2h", "45m", "3d": how long since {@link iso}. */
function shortSince(iso: string, now: number) {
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

function doneLabel(
  assignment: AssignmentDTO,
  byViewer: boolean,
  timeZone: string,
  now: number,
  viewerId: string,
) {
  // Done together ("Who did it?"): "Done by you and Ben 9:40 PM", "Done by Farhan and you".
  const together = doneByLine(assignment, viewerId)
  if (together) {
    const time = clock(assignment.completedAt, timeZone)
    return `${together}${time ? ` ${time}` : ""}`
  }
  const by =
    !byViewer && assignment.completedByDisplayName
      ? ` by ${firstName(assignment.completedByDisplayName)}`
      : ""
  const at = assignment.completedAt ? new Date(assignment.completedAt).getTime() : Number.NaN
  if (!by && !Number.isNaN(at) && now - at < 60_000) return "Done just now"
  const time = clock(assignment.completedAt, timeZone)
  return `Done${by}${time ? ` ${time}` : ""}`
}

/** What a chore card needs to know about the viewer and the household. */
export type ChoreCardContext = Pick<HomeTodayInput, "viewerId" | "timeZone" | "now"> &
  Partial<Pick<HomeTodayInput, "viewerName" | "thanksDetail">>

/** One chore as a card (Figma 525:73): its status line, its small detail, and its done line. */
export function yoursChore(
  assignment: AssignmentDTO,
  input: ChoreCardContext,
  surface: CardSurface,
): HomeYoursChore {
  const { viewerId, timeZone, now } = input
  const job = assignment.kind === "AS_NEEDED"
  const category = job
    ? (assignment.categoryName ?? "Household job")
    : categoryWithRepeat(assignment)
  const asked = askedBySomeoneElse(assignment, viewerId)
  const overdue = isPastDeadline(assignment, now)
  const done = assignment.status === "COMPLETED" || assignment.status === "SKIPPED"
  let tone: HomeStatusTone = "due"
  let statusText: string
  const needsDoing = isNeedsDoingDue(assignment, now)
  if (asked && !(job && overdue)) {
    // Someone else asked: amber and first, unless it's a job that is late: that reads Overdue. With
    // "Needs doing" it says until when; who asked is the line below (F53).
    tone = "asked"
    statusText = needsDoing
      ? needsDoingLabel(assignment, timeZone, now)
      : job
        ? `${firstName(asked.byDisplayName)} asked ${timeAgo(asked.at, now)}`
        : `${firstName(asked.byDisplayName)} reminded you ${timeAgo(asked.at, now)}`
  } else if (needsDoing) {
    tone = "needs"
    statusText = needsDoingLabel(assignment, timeZone, now)
  } else if (overdue) {
    tone = "overdue"
    statusText = `Overdue · was due ${
      job && assignment.dueAt
        ? deadlineWords(
            assignment.dueAt,
            timeZone,
            now,
            assignment.kind,
            assignment.dueTimeFromFlag,
          )
        : assignmentDate(assignment, timeZone)
    }`
  } else if (job) {
    statusText = assignment.dueAt
      ? `Due ${deadlineWords(assignment.dueAt, timeZone, now, assignment.kind, assignment.dueTimeFromFlag)} · ${category}`
      : `When needed · ${category}`
  } else {
    const time = assignmentTime(assignment, timeZone)
    statusText = `Due ${time ?? "today"} · ${category}`
  }
  // While it needs doing, who asked takes the place of the last completion and its thanks.
  const askedLine = needsDoing ? askedLabel(assignment, viewerId, now) : null
  const lastDone = job && !needsDoing && assignment.lastDone ? assignment.lastDone : null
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
    lastDoneThanks:
      !covering && lastDone && input.thanksDetail
        ? { summary: lastDone.thanks ?? null, detail: input.thanksDetail(assignment) }
        : null,
    detail:
      [covering, askedLine].filter(Boolean).join(" · ") ||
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
              viewerId,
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
  return item.tone === "overdue" || item.tone === "needs" ? 1 : 2
}

/**
 * Yours today: the viewer's chores due today or overdue, "When needed" jobs on their turn that are
 * part of their day ({@link isMyJobToday}), and requests to them. Waiting on you first, then overdue, then by due time, then done.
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
      isMyJobToday(assignment, input.viewerId, input.timeZone, input.now) ||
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
  const earlierIds = new Set(earlier.map((assignment) => assignment.id))
  const listedRows = [...input.today, ...earlier]
    .filter(
      (assignment) =>
        assignment.kind !== "AS_NEEDED" &&
        (assignment.status === "PENDING" || assignment.status === "COMPLETED") &&
        assignment.assignees.length > 0 &&
        !isMine(assignment, viewerId) &&
        !(assignment.status === "COMPLETED" && assignment.actions?.canUndo),
    )
    .map((assignment): { row: HomeHouseRow; order: number; due: number; earlier: boolean } => {
      const done = assignment.status === "COMPLETED"
      const overdue = isPastDeadline(assignment, now)
      const flag = assignment.status === "PENDING" ? assignment.flag : null
      const doneBy =
        done && assignment.completedByDisplayName
          ? firstName(assignment.completedByDisplayName)
          : null
      const names = sharedNames(assignment.assignees)
      const doneByOwner = assignment.assignees.some(
        (assignee) => firstName(assignee.displayName) === doneBy,
      )
      const whoLine = done
        ? `${doneBy && !doneByOwner ? `${names} · done by ${doneBy}` : `${names} · done`}${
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
        people: facesFor(assignment.assignees),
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
      return {
        row,
        order: done ? 2 : overdue ? 0 : 1,
        due: dueMillis(assignment),
        earlier: earlierIds.has(assignment.id),
      }
    })
    .sort(
      (left, right) =>
        left.order - right.order || (left.due < right.due ? -1 : left.due > right.due ? 1 : 0),
    )
  const rows = listedRows.map(({ row }) => row)
  const done = rows.filter((row) => row.state === "done").length
  // Nothing of today's, only chores left over from earlier days: say how many are overdue.
  const onlyEarlier = rows.length > 0 && listedRows.every((entry) => entry.earlier)
  return {
    label: !rows.length
      ? ""
      : onlyEarlier
        ? `${rows.length} OVERDUE`
        : `${done} OF ${rows.length} DONE`,
    rows,
  }
}

/**
 * A job is waiting on someone once it's asked for (flagged) or past its backstop (F55); until
 * then it's simply there for when it's needed.
 */
/** Asked for, or past its backstop by the clock (so it turns waiting without a refetch). */
function jobWaiting(assignment: AssignmentDTO, now: number) {
  return Boolean(assignment.flag) || isPastDeadline(assignment, now)
}

/**
 * The jobs list's right side: "Overdue 1h" once it's late, whoever asked and whenever, "Asked 1h"
 * when someone asked in time, else "When needed".
 */
function jobRow(assignment: AssignmentDTO, input: HomeTodayInput): HomeHouseRow {
  const { viewerId, now } = input
  const turn = jobTurn(assignment)
  const yourTurn = turn?.userId === viewerId
  const flag = assignment.flag ?? null
  const overdue = isPastDeadline(assignment, now)
  return {
    id: assignment.id,
    surface: "job",
    title: assignment.title,
    people: facesFor(turn ? [turn] : []),
    whoLine: !turn
      ? "Nobody's turn yet"
      : yourTurn
        ? "Your turn"
        : `${firstName(turn.displayName)}'s turn`,
    state: isNeedsDoingDue(assignment, now) ? "needs" : overdue ? "overdue" : "due",
    meta: overdue
      ? assignment.dueAt
        ? `Overdue ${shortSince(assignment.dueAt, now)}`
        : "Overdue"
      : flag
        ? `Asked ${shortSince(flag.at, now)}`
        : "When needed",
    thanks: null,
    thanksDetail: assignment.title,
    canUndo: false,
  }
}

/**
 * One collapsed row for the open jobs that aren't already in Yours today, the viewer's own turn
 * included ("Garbage (your turn)"), and the list it opens; null when there are none.
 */
export function jobsSummary(input: HomeTodayInput): HomeJobsSummary | null {
  const open = input.jobs.filter((assignment) => assignment.status === "PENDING")
  const others = open.filter(
    (assignment) => !isMyJobToday(assignment, input.viewerId, input.timeZone, input.now),
  )
  if (others.length === 0) return null
  const waiting = others.filter((assignment) => jobWaiting(assignment, input.now))
  const first = waiting[0] ?? others[0]
  const turn = jobTurn(first)
  const whose = !turn
    ? "nobody's turn"
    : turn.userId === input.viewerId
      ? "your turn"
      : firstName(turn.displayName)
  return {
    count: others.length,
    label:
      waiting.length > 0
        ? `${waiting.length} WAITING`
        : `${others.length} ${others.length === 1 ? "JOB" : "JOBS"}`,
    line:
      waiting.length > 0
        ? `${waiting.length} waiting · ${first.title} (${whose})`
        : `${others.length} when needed · ${first.title} (${whose})`,
    rows: others.map((assignment) => jobRow(assignment, input)),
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

/** The sheet for a housemate's chore or a household job (Figma 551:1240). */
export interface HousemateSheetView {
  id: string
  surface: CardSurface
  title: string
  /** Whose it is: the person whose turn a job is, or every assignee of a chore. */
  people: HomeFaces
  /** "Kazi's turn" / "Sam's chore" / "Matthew & Abubakar's chore" / "Shared by 5". */
  whose: string
  /** "When needed · turns rotate" / "Kitchen · Every week". */
  sub: string
  tone: "due" | "overdue" | "needs"
  /**
   * "Overdue · was due Wed, Dec 2 by 11:00 PM" / "Due by 7:00 PM today" / "Needs doing by 8:50 AM
   * tomorrow" (a job asked for with "Needs doing", F53).
   */
  statusText: string
  /** "Sam asked 5 min ago" while it needs doing; it takes the place of the last completion. */
  asked: string | null
  /** "2 of 6 steps", for a chore with a checklist (View steps opens it). */
  stepsLabel: string | null
  /** "Last done Sun by Kazi" with its thanks, for a job that has been done before. */
  lastDone: { label: string; thanks: ThanksSummary | null; detail: string } | null
  /** "I did it": only on a household job (anyone in the rotation), never a scheduled chore. */
  canComplete: boolean
  /** "Needs doing" is offered: a job any time, a housemate's chore once it is overdue. */
  canRemind: boolean
  reminder: JobReminderView | null
  /** The footnote under the buttons. */
  footnote: string | null
}

/** "Sam's chore", "Matthew & Abubakar's chore", "Shared by 5". */
function choreOwners(people: Person[]) {
  if (people.length > 2) return `Shared by ${people.length}`
  if (people.length === 2)
    return `${firstName(people[0].displayName)} & ${firstName(people[1].displayName)}'s chore`
  return `${firstName(people[0].displayName)}'s chore`
}

/** "Sends Sam a reminder.", "Sends them both a reminder.", "Sends all 5 a reminder." */
function sendsReminderTo(people: Person[]) {
  if (people.length > 2) return `Sends all ${people.length} a reminder.`
  if (people.length === 2) return "Sends them both a reminder."
  return `Sends ${firstName(people[0].displayName)} a reminder.`
}

export function housemateSheetView(
  assignment: AssignmentDTO,
  viewerId: string,
  timeZone: string,
  now: number,
  thanksDetail: (assignment: AssignmentDTO) => string,
): HousemateSheetView {
  const job = assignment.kind === "AS_NEEDED"
  const turn = job ? jobTurn(assignment) : null
  // Everyone it notifies: whose turn a job is, or all of a chore's assignees but the viewer.
  const people: Person[] = job
    ? turn
      ? [turn]
      : []
    : assignment.assignees.filter((assignee) => assignee.userId !== viewerId)
  const yours = job ? turn?.userId === viewerId : people.length === 0
  const overdue = isPastDeadline(assignment, now)
  const needsDoing = isNeedsDoingDue(assignment, now)
  const due = assignment.dueAt
    ? deadlineWords(assignment.dueAt, timeZone, now, assignment.kind, assignment.dueTimeFromFlag)
    : null
  const canRemind = Boolean(assignment.actions?.canFlag) && !yours && people.length > 0
  const reminder = canRemind ? jobReminder(assignment.flag?.at ?? null, timeZone, now) : null
  const lastDone = needsDoing ? null : (assignment.lastDone ?? null)
  const steps = assignment.steps && assignment.steps.total > 0 ? assignment.steps : null
  let footnote: string | null = null
  if (reminder?.state === "reminder-sent") footnote = `${reminder.remindAgainLabel}.`
  else if (reminder?.state === "remind-again" && assignment.flag)
    footnote = `Your last reminder was ${timeAgo(assignment.flag.at, now)}.`
  else if (reminder) footnote = `${sendsReminderTo(people)} One every 2 hours.`
  else if (!job && !overdue && !yours && assignment.status === "PENDING")
    footnote = "You can send a reminder if it becomes overdue."
  return {
    id: assignment.id,
    surface: job ? "job" : "card",
    title: assignment.title,
    people: facesFor(people),
    whose: job
      ? !turn
        ? "Nobody's turn yet"
        : yours
          ? "Your turn"
          : `${firstName(turn.displayName)}'s turn`
      : people.length === 0
        ? "Your chore"
        : choreOwners(people),
    sub: job ? "When needed · turns rotate" : categoryWithRepeat(assignment),
    tone: needsDoing ? "needs" : overdue ? "overdue" : "due",
    asked: needsDoing ? askedLabel(assignment, viewerId, now) : null,
    statusText: needsDoing
      ? needsDoingLabel(assignment, timeZone, now)
      : overdue
        ? `Overdue · was due ${due ? (job ? due : due.replace(/^by /, "")) : assignmentDate(assignment, timeZone)}`
        : due
          ? `Due ${due}`
          : job
            ? "Whenever it's needed"
            : "Due today",
    stepsLabel: steps ? `${steps.ticked} of ${steps.total} steps` : null,
    lastDone: lastDone
      ? {
          label: `Last done ${timeAgo(lastDone.at, now)} by ${
            lastDone.byUserId === viewerId ? "you" : firstName(lastDone.byDisplayName)
          }`,
          thanks: lastDone.thanks ?? null,
          detail: thanksDetail(assignment),
        }
      : null,
    canComplete: job && assignment.status === "PENDING" && assignment.canComplete,
    canRemind,
    reminder,
    footnote,
  }
}
