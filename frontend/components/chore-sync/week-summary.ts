import { dayKeyIn, formatLongWeekdayDate } from "@/lib/datetime"
import type { AssignmentDTO } from "@/lib/household/chores"

export type WeekSummaryState =
  "OVERDUE" | "DUE_TODAY" | "ALL_COMPLETE" | "ON_TRACK" | "NOT_STARTED" | "NO_ASSIGNMENTS"

export type WeekSummaryCounts = {
  assigned: number
  completed: number
  dueToday: number
  overdue: number
}

export type WeekSummaryMessage = {
  title: string
  body: string
}

type MessageTemplate = {
  title: string
  body: string
}

export const WEEK_SUMMARY_TEMPLATES: Record<WeekSummaryState, MessageTemplate[]> = {
  OVERDUE: [
    {
      title: "You've got unfinished business.",
      body: "{overdue} {overdueChoreWord} slipped past the deadline.",
    },
    {
      title: "One thing needs your attention.",
      body: "Clear the overdue work and you're back on track.",
    },
    {
      title: "A chore is waiting on you.",
      body: "Probably judging you a little.",
    },
    {
      title: "Tiny rescue mission.",
      body: "You've got {overdue} overdue {overdueChoreWord} to knock out.",
    },
    {
      title: "Let's clean up the backlog.",
      body: "{overdue} overdue {overdueChoreWord} {overdueVerb} between you and glory.",
    },
  ],
  DUE_TODAY: [
    {
      title: "Today's mission: {dueToday} {dueTodayChoreWord}.",
      body: "Then you're clear.",
    },
    {
      title: "A couple things for today.",
      body: "You're otherwise right on track.",
    },
    {
      title: "Today called.",
      body: "It wants {dueToday} {dueTodayChoreWord} done.",
    },
    {
      title: "Almost there.",
      body: "{dueToday} {dueTodayChoreWord} {dueTodayVerb} due before the day's over.",
    },
    {
      title: "Your future self says thanks.",
      body: "You've got {dueToday} {dueTodayThingWord} due today.",
    },
  ],
  ALL_COMPLETE: [
    {
      title: "You're all caught up.",
      body: "Everything assigned to you is handled.",
    },
    {
      title: "Clean sweep.",
      body: "You finished everything on your list.",
    },
    {
      title: "Nothing left on your plate.",
      body: "Your week is officially clear.",
    },
    {
      title: "Chore zero achieved.",
      body: "Go enjoy it before someone adds another one.",
    },
    {
      title: "Look at you being responsible.",
      body: "Every assigned chore is complete.",
    },
  ],
  ON_TRACK: [
    {
      title: "Nice progress.",
      body: "You've finished {completed} of {assigned} chores.",
    },
    {
      title: "You're keeping things moving.",
      body: "{remaining} {remainingChoreWord} left this week.",
    },
    {
      title: "Looking good so far.",
      body: "{completed} of {assigned} done this week.",
    },
    {
      title: "Solid work. Keep it rolling.",
      body: "{completed} down, {remaining} to go.",
    },
    {
      title: "The list is getting shorter.",
      body: "Exactly how we like it.",
    },
  ],
  // Chores this week, none done by you, nothing due (F62): plain, no praise for work not done,
  // and no "later this week", since a counted chore may already be done by someone else.
  NOT_STARTED: [
    {
      title: "Nothing due yet.",
      body: "{assigned} {assignedChoreWord} this week, none due today.",
    },
    {
      title: "Your week is set.",
      body: "{assigned} {assignedChoreWord} this week. Nothing due today.",
    },
    {
      title: "A calm start.",
      body: "Nothing's due today. {assigned} {assignedChoreWord} this week.",
    },
  ],
  NO_ASSIGNMENTS: [
    {
      title: "You're clear this week.",
      body: "Nothing has been assigned to you yet.",
    },
    {
      title: "Quiet week.",
      body: "No chores on your list right now.",
    },
    {
      title: "Nothing on your plate.",
      body: "Enjoy it while it lasts.",
    },
    {
      title: "The chore gods have spared you.",
      body: "For now.",
    },
    {
      title: "Suspiciously peaceful.",
      body: "You have no assignments this week.",
    },
  ],
}

const plural = (count: number, singular: string, pluralForm = `${singular}s`) =>
  count === 1 ? singular : pluralForm

export function getWeekSummaryState(counts: WeekSummaryCounts): WeekSummaryState {
  if (counts.overdue > 0) return "OVERDUE"
  if (counts.dueToday > 0) return "DUE_TODAY"
  if (counts.assigned > 0 && counts.completed === counts.assigned) return "ALL_COMPLETE"
  if (counts.assigned > 0 && counts.completed === 0) return "NOT_STARTED"
  if (counts.assigned > 0) return "ON_TRACK"
  return "NO_ASSIGNMENTS"
}

/** "2026-12-06" in {@link timeZone}, or the device's zone when it is missing or invalid. */
export function getLocalDateKey(date = new Date(), timeZone?: string) {
  return dayKeyIn(date, timeZone)
}

function stableHash(value: string) {
  let hash = 2166136261
  for (let index = 0; index < value.length; index += 1) {
    hash = Math.imul(hash ^ value.charCodeAt(index), 16777619)
  }
  return hash >>> 0
}

export function getDailyMessageIndex(userId: string, dateKey: string, state: WeekSummaryState) {
  const count = WEEK_SUMMARY_TEMPLATES[state].length
  return stableHash(`${userId}|${dateKey}|${state}`) % count
}

export function getWeekSummaryMessage(
  state: WeekSummaryState,
  counts: WeekSummaryCounts,
  userId: string,
  dateKey: string,
): WeekSummaryMessage {
  const template = WEEK_SUMMARY_TEMPLATES[state][getDailyMessageIndex(userId, dateKey, state)]
  const replacements: Record<string, string> = {
    assigned: String(counts.assigned),
    assignedChoreWord: plural(counts.assigned, "chore"),
    completed: String(counts.completed),
    dueToday: String(counts.dueToday),
    dueTodayChoreWord: plural(counts.dueToday, "chore"),
    dueTodayThingWord: plural(counts.dueToday, "thing"),
    overdue: String(counts.overdue),
    overdueChoreWord: plural(counts.overdue, "chore"),
    overdueVerb: counts.overdue === 1 ? "stands" : "stand",
    dueTodayVerb: counts.dueToday === 1 ? "is" : "are",
    remaining: String(Math.max(0, counts.assigned - counts.completed)),
    remainingChoreWord: plural(Math.max(0, counts.assigned - counts.completed), "chore"),
  }
  const interpolate = (copy: string) =>
    copy.replace(/\{(\w+)\}/g, (_, key: string) => replacements[key] ?? `{${key}}`)
  return { title: interpolate(template.title), body: interpolate(template.body) }
}

function scheduledDateKey(assignment: AssignmentDTO) {
  return /^(\d{4}-\d{2}-\d{2})/.exec(assignment.scheduledFor)?.[1] ?? null
}

export function getUpcomingAssignments(
  assignments: AssignmentDTO[],
  todayAssignments: AssignmentDTO[],
  todayKey: string,
) {
  const todayIds = new Set(todayAssignments.map(({ id }) => id))
  return assignments
    .filter((assignment) => {
      const dateKey = scheduledDateKey(assignment)
      // Skipped days stay listed (labelled) so an owner or admin can undo the skip.
      return (
        ((assignment.status === "PENDING" && !assignment.overdue) ||
          assignment.status === "SKIPPED") &&
        !todayIds.has(assignment.id) &&
        dateKey !== null &&
        dateKey > todayKey
      )
    })
    .sort((left, right) => {
      const dateDifference = (scheduledDateKey(left) ?? "").localeCompare(
        scheduledDateKey(right) ?? "",
      )
      if (dateDifference !== 0) return dateDifference
      return (left.dueAt ?? "").localeCompare(right.dueAt ?? "")
    })
}

export function groupAssignmentsByDate(assignments: AssignmentDTO[]) {
  return assignments.reduce<{ dateKey: string; assignments: AssignmentDTO[] }[]>(
    (groups, assignment) => {
      const dateKey = scheduledDateKey(assignment)
      if (!dateKey) return groups
      const lastGroup = groups.at(-1)
      if (lastGroup?.dateKey === dateKey) lastGroup.assignments.push(assignment)
      else groups.push({ dateKey, assignments: [assignment] })
      return groups
    },
    [],
  )
}

export function formatUpcomingDateLabel(dateKey: string, todayKey: string) {
  const date = new Date(`${dateKey}T12:00:00Z`)
  const today = new Date(`${todayKey}T12:00:00Z`)
  const daysUntil = (date.getTime() - today.getTime()) / 86_400_000
  if (daysUntil === 1) return "Tomorrow"
  // "Saturday, Dec 5" on every device, as on the rest of Home.
  return formatLongWeekdayDate(dateKey)
}
