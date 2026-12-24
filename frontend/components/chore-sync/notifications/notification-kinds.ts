import type { Notification } from "@/lib/notifications/api"
import type { CategoryIconName } from "../category-icon"

/** Where a notification leads (Figma N9). */
export type NotificationDestination =
  "my-chores" | "request" | "board-post" | "board-list" | "household" | "progress"

const chore = (icon: CategoryIconName) => ({ icon, opens: "my-chores" as const })
const request = { icon: "who", opens: "request" } as const
const post = { icon: "board", opens: "board-post" } as const
const household = { icon: "household", opens: "household" } as const
const progress = { icon: "progress", opens: "progress" } as const

const kinds: Record<string, { icon: CategoryIconName; opens: NotificationDestination }> = {
  CHORE_DUE_SOON: chore("schedule"),
  CHORE_DUE_NOW: chore("schedule"),
  CHORE_OVERDUE: chore("schedule"),
  CHORE_NEEDS_DOING: chore("schedule"),
  CHORE_OCCURRENCE_MOVED: chore("schedule"),
  CHORE_OCCURRENCE_SKIPPED: chore("schedule"),
  AWAY_MODE_ENDING: chore("schedule"),
  CHORE_COMPLETED: chore("done"),
  CHORE_DONE_WITH_YOU: chore("done"),
  CHORE_ASSIGNED: chore("who"),
  CHORE_TURN: chore("who"),
  CHORE_TURN_MOVED: chore("who"),
  CHORE_COVERING: chore("who"),
  CHORE_NEEDS_SOMEONE: chore("who"),
  REQUEST_HANDOFF_ASK: request,
  REQUEST_SWAP_ASK: request,
  REQUEST_ACCEPTED: request,
  REQUEST_DECLINED: request,
  REQUEST_UNCLAIMED: request,
  REQUEST_EXPIRED: request,
  BOARD_POST_NEW: post,
  BOARD_POST_CHANGED: post,
  BOARD_POST_REMIND: post,
  BOARD_EVENT_REMINDER: post,
  BOARD_LIST_NEEDED_TODAY: { icon: "board", opens: "board-list" },
  HOUSEHOLD_JOINED: household,
  HOUSEHOLD_MEMBER_LEFT: household,
  HOUSEHOLD_NEW_OWNER: household,
  HOUSEHOLD_OWNER_CHANGED: household,
  INVITE_ACCEPTED: household,
  PROGRESS_WEEKLY_RECAP: progress,
  PROGRESS_STREAK_RISK: progress,
  THANKS_RECEIVED: { icon: "thanks", opens: "progress" },
}

/** A type the app doesn't know yet uses Household. */
export function notificationKind(type: string) {
  return kinds[type] ?? household
}

/** What to say when what a notification opens is gone (Figma N8); null when it can't be. */
export function goneMessage(item: Pick<Notification, "referenceType" | "referenceId">) {
  if (!item.referenceId) return null
  switch (item.referenceType) {
    case "BOARD_POST":
      return "This post was deleted."
    case "BOARD_LIST":
      return "This list was removed."
    case "CHORE_REQUEST":
      return REQUEST_CLOSED
    case "CHORE_ASSIGNMENT":
    case "CHORE_SCHEDULE":
      return "This chore isn’t on the schedule anymore."
    default:
      return null
  }
}

export const REQUEST_CLOSED = "This request was already answered or closed."
