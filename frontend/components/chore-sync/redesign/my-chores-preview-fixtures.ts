import type { AssignmentDTO } from "@/lib/household/chores"
import type { ThanksSummary } from "@/lib/progress/thanks"
import { createMyChoresApplicationViewModel } from "./my-chores-application-adapter"
import { PREVIEW_NOW, PREVIEW_TIME_ZONE, PREVIEW_VIEWER } from "./home-preview-fixtures"
import type { MyChoresViewModel } from "./my-chores-screen-view"

/**
 * Design-preview data for My Chores (Figma 553:331 Upcoming, 553:721 Completed). It runs through
 * the real adapter, so the preview shows what the app would. "Now" is Home's preview clock: Friday,
 * Dec 4, 2:00 PM in New York.
 */

const SAM = { userId: "sam", displayName: "Sam" }
const MATTHEW = { userId: "matthew", displayName: "Matthew" }
const ABUBAKAR = { userId: "abubakar", displayName: "Abubakar" }
const MAYA = { userId: "maya", displayName: "Maya" }
const KAZI = { userId: "kazi", displayName: "Kazi" }

const NO_ACTIONS = {
  canMove: false,
  canSkip: false,
  canUnskip: false,
  canReassign: false,
  moveEarliest: null,
  moveLatest: null,
  maxAssignees: 1,
}

function chore(id: string, title: string, overrides: Partial<AssignmentDTO> = {}): AssignmentDTO {
  return {
    id,
    householdId: "preview",
    choreId: `chore-${id}`,
    categoryName: "Kitchen",
    categoryIcon: "🍽️",
    title,
    scheduledFor: "2026-12-04",
    dueAt: "2026-12-04T23:00:00Z",
    status: "PENDING",
    priority: "NORMAL",
    difficulty: 1,
    estimatedMinutes: null,
    assignees: [PREVIEW_VIEWER],
    canComplete: true,
    completedAt: null,
    completedByDisplayName: null,
    overdue: false,
    kind: "CALENDAR",
    actions: { ...NO_ACTIONS, canMove: true, canSkip: true },
    ...overrides,
  }
}

function thanks(
  recipient: { userId: string; displayName: string },
  sourceId: string,
  parts: Partial<ThanksSummary> = {},
): ThanksSummary {
  return {
    sourceType: "COMPLETION",
    sourceId,
    recipient: { ...recipient, avatarUrl: null },
    count: 0,
    senders: [],
    topSticker: null,
    viewerThanked: false,
    viewerSticker: null,
    canThank: false,
    set: "kitchen",
    setName: "Kitchen set",
    stickers: ["appreciated", "lifesaver", "spotless", "legend"],
    ...parts,
  }
}

const upcoming: AssignmentDTO[] = [
  chore("toilet-paper", "Restock toilet paper", {
    kind: "AS_NEEDED",
    categoryName: "Bathroom",
    categoryIcon: "🛁",
    scheduledFor: "2026-12-01",
    dueAt: null,
    assignees: [PREVIEW_VIEWER],
    turn: PREVIEW_VIEWER,
    lastDone: {
      at: "2026-12-03T22:00:00Z",
      byUserId: MAYA.userId,
      byDisplayName: MAYA.displayName,
      completionId: "c-toilet-paper",
      thanks: thanks(MAYA, "c-toilet-paper", { canThank: true }),
    },
    actions: { ...NO_ACTIONS, canFlag: true },
  }),
  chore("bathroom", "Clean bathroom", {
    categoryName: "Bathroom",
    categoryIcon: "🛁",
    scheduledFor: "2026-12-02",
    dueAt: "2026-12-03T04:00:00Z",
    estimatedMinutes: 60,
    assignees: [PREVIEW_VIEWER, ABUBAKAR],
    overdue: true,
    steps: { total: 6, ticked: 2, canTick: true, items: [] },
  }),
  chore("kitchen-floor", "Kitchen floor", {
    scheduledFor: "2026-12-05",
    dueAt: "2026-12-05T23:00:00Z",
    estimatedMinutes: 30,
    priority: "HIGH",
  }),
  chore("vacuum", "Vacuum living room", {
    categoryName: "Living room",
    categoryIcon: "🏠",
    scheduledFor: "2026-12-06",
    dueAt: "2026-12-06T22:00:00Z",
    estimatedMinutes: 25,
    originalDate: "2026-12-05",
    moved: true,
    awayFrom: SAM,
  }),
  chore("laundry", "Laundry", {
    categoryName: "Laundry",
    categoryIcon: "🧺",
    scheduledFor: "2026-12-07",
    dueAt: "2026-12-08T00:00:00Z",
    estimatedMinutes: 35,
    assignees: [PREVIEW_VIEWER, SAM],
  }),
  chore("plants", "Water the plants", {
    categoryName: "Plants",
    categoryIcon: "🪴",
    scheduledFor: "2026-12-08",
    dueAt: "2026-12-08T14:00:00Z",
    estimatedMinutes: 10,
  }),
]

const done = (
  id: string,
  title: string,
  at: string,
  by: { userId: string; displayName: string },
  overrides: Partial<AssignmentDTO> = {},
) =>
  chore(id, title, {
    status: "COMPLETED",
    canComplete: false,
    completedAt: at,
    completedByDisplayName: by.displayName,
    completedByUserId: by.userId,
    actions: NO_ACTIONS,
    thanks: thanks(by, `c-${id}`),
    ...overrides,
  })

const completed: AssignmentDTO[] = [
  done("organic", "Take out organic", "2026-12-04T15:57:00Z", PREVIEW_VIEWER, {
    categoryName: "Trash",
    categoryIcon: "🗑️",
    assignees: [MATTHEW],
    thanks: thanks(PREVIEW_VIEWER, "c-organic", {
      count: 1,
      senders: [{ ...ABUBAKAR, avatarUrl: null }],
      topSticker: { key: "lifesaver", count: 1 },
    }),
  }),
  done("microwave", "Clean microwave", "2026-12-04T14:40:00Z", PREVIEW_VIEWER),
  done("laundry-done", "Laundry", "2026-12-04T01:10:00Z", SAM, {
    categoryName: "Laundry",
    categoryIcon: "🧺",
    thanks: thanks(SAM, "c-laundry-done", { canThank: true }),
  }),
  done("plants-done", "Water the plants", "2026-12-03T14:00:00Z", PREVIEW_VIEWER, {
    categoryName: "Plants",
    categoryIcon: "🪴",
  }),
  done("garbage", "Take out garbage", "2026-12-02T02:21:00Z", PREVIEW_VIEWER, {
    categoryName: "Trash",
    categoryIcon: "🗑️",
    assignees: [MATTHEW],
  }),
  done("shower", "Clean shower tub", "2026-12-01T23:00:00Z", KAZI, {
    categoryName: "Bathroom",
    categoryIcon: "🛁",
  }),
]

export const myChoresPreviewFixture: MyChoresViewModel = createMyChoresApplicationViewModel({
  upcoming,
  completed,
  currentUserId: PREVIEW_VIEWER.userId,
  currentUserName: PREVIEW_VIEWER.displayName,
  householdName: "The Common Room",
  householdTimezone: PREVIEW_TIME_ZONE,
  householdId: "preview",
  completingIds: new Set(),
  now: PREVIEW_NOW.getTime(),
  status: "loaded",
  errorMessage: null,
  refreshError: null,
  actionError: null,
})

export type MyChoresPreviewScenario =
  | "upcoming"
  | "completed"
  | "empty-upcoming"
  | "empty-completed"
  | "loading"
  | "error"
  | "refresh-error"
  | "pending"

export function createMyChoresScenario(scenario: MyChoresPreviewScenario): MyChoresViewModel {
  switch (scenario) {
    case "empty-upcoming":
      return {
        ...myChoresPreviewFixture,
        attentionChore: null,
        upcomingChores: [],
        householdJobs: [],
      }
    case "empty-completed":
      return {
        ...myChoresPreviewFixture,
        completedChores: [],
        completedGroups: [],
      }
    case "loading":
      return { ...myChoresPreviewFixture, status: "loading" }
    case "error":
      return {
        ...myChoresPreviewFixture,
        status: "error",
        errorMessage: "Your list is temporarily unavailable. Please try again.",
      }
    case "refresh-error":
      return {
        ...myChoresPreviewFixture,
        refreshError: "Unable to refresh your chores. Your current list is still available.",
      }
    case "pending":
      return {
        ...myChoresPreviewFixture,
        upcomingChores: myChoresPreviewFixture.upcomingChores.map((chore) =>
          chore.id === "kitchen-floor"
            ? { ...chore, card: { ...chore.card, completing: true } }
            : chore,
        ),
        completingIds: ["kitchen-floor"],
      }
    case "completed":
    case "upcoming":
    default:
      return myChoresPreviewFixture
  }
}
