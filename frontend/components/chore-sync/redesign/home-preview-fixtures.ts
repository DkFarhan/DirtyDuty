import type { AssignmentDTO, HouseholdDashboard } from "@/lib/household/chores"
import type { RequestItemView } from "@/lib/household/requests"
import type { ThanksSummary } from "@/lib/progress/thanks"
import { createHomeApplicationViewModel } from "./home-application-adapter"
import type { HomeScreenViewModel } from "./home-screen-view"

/**
 * Design-preview data for Home (Figma 539:925 / 544:2 and the edge-case boards). It runs through
 * the real adapter, so the preview shows what the app would.
 */

export const PREVIEW_TIME_ZONE = "America/New_York"
/** Friday, Dec 4, 2:00 PM in the preview household. */
export const PREVIEW_NOW = new Date("2026-12-04T19:00:00Z")
export const PREVIEW_VIEWER = { userId: "alex", displayName: "Alex" }

const SAM = { userId: "sam", displayName: "Sam" }
const MATTHEW = { userId: "matthew", displayName: "Matthew" }
const MAYA = { userId: "maya", displayName: "Maya" }
const KAZI = { userId: "kazi", displayName: "Kazi" }
const ABUBAKAR = { userId: "abubakar", displayName: "Abubakar" }

export const PREVIEW_COLORS: Record<string, string> = {
  alex: "teal",
  sam: "coral",
  matthew: "blue",
  maya: "amber",
  kazi: "green",
  abubakar: "violet",
}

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
    categoryIcon: null,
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
  viewerSticker: string | null,
): ThanksSummary {
  return {
    sourceType: "COMPLETION",
    sourceId,
    recipient: { ...recipient, avatarUrl: null },
    count: viewerSticker ? 1 : 0,
    senders: viewerSticker ? [{ ...PREVIEW_VIEWER, avatarUrl: null }] : [],
    topSticker: viewerSticker ? { key: viewerSticker, count: 1 } : null,
    viewerThanked: Boolean(viewerSticker),
    viewerSticker,
    canThank: !viewerSticker,
    set: "kitchen",
    setName: "Kitchen set",
    stickers: ["appreciated", "lifesaver", "spotless", "legend"],
  }
}

const doneByYou = (id: string, title: string, at: string, category = "Kitchen") =>
  chore(id, title, {
    categoryName: category,
    status: "COMPLETED",
    canComplete: false,
    completedAt: at,
    completedByDisplayName: PREVIEW_VIEWER.displayName,
    actions: { ...NO_ACTIONS, canUndo: true },
  })

const houseRows: AssignmentDTO[] = [
  chore("organic", "Take out organic", {
    assignees: [MATTHEW, ABUBAKAR],
    dueAt: "2026-12-04T17:00:00Z",
    overdue: true,
    canComplete: true,
    flag: { at: "2026-12-04T18:00:00Z", byUserId: "alex", byDisplayName: "Alex" },
    actions: { ...NO_ACTIONS, canFlag: true },
  }),
  chore("dishes", "Dishes", {
    assignees: [MAYA],
    status: "COMPLETED",
    canComplete: false,
    completedAt: "2026-12-04T16:20:00Z",
    completedByDisplayName: "Maya",
    thanks: thanks(MAYA, "c-dishes", null),
    actions: NO_ACTIONS,
  }),
  chore("laundry", "Laundry", {
    assignees: [KAZI],
    categoryName: "Laundry",
    status: "COMPLETED",
    canComplete: false,
    completedAt: "2026-12-04T14:05:00Z",
    completedByDisplayName: "Kazi",
    thanks: thanks(KAZI, "c-laundry", "appreciated"),
    actions: NO_ACTIONS,
  }),
]

const upcoming: AssignmentDTO[] = [
  chore("mop", "Mop the kitchen floor", {
    scheduledFor: "2026-12-05",
    dueAt: "2026-12-05T15:00:00Z",
  }),
  chore("bathroom", "Clean bathroom", {
    scheduledFor: "2026-12-05",
    dueAt: "2026-12-05T20:00:00Z",
    categoryName: "Bathroom",
    assignees: [SAM],
    canComplete: false,
  }),
]

const jobs: AssignmentDTO[] = [
  chore("garbage", "Take out garbage", {
    kind: "AS_NEEDED",
    categoryName: "Kitchen",
    scheduledFor: "2026-12-03",
    dueAt: null,
    turn: PREVIEW_VIEWER,
    flag: { at: "2026-12-04T18:35:00Z", byUserId: "maya", byDisplayName: "Maya" },
    lastDone: { at: "2026-12-01T22:00:00Z", byUserId: "kazi", byDisplayName: "Kazi" },
    actions: { ...NO_ACTIONS, canFlag: true },
  }),
  chore("bins", "Bins to the curb", {
    kind: "AS_NEEDED",
    categoryName: "Outside",
    scheduledFor: "2026-12-02",
    dueAt: null,
    assignees: [KAZI],
    turn: KAZI,
    lastDone: { at: "2026-12-02T15:00:00Z", byUserId: "sam", byDisplayName: "Sam" },
    actions: { ...NO_ACTIONS, canFlag: true },
  }),
  chore("recycling", "Recycling", {
    kind: "AS_NEEDED",
    categoryName: "Kitchen",
    scheduledFor: "2026-12-03",
    dueAt: null,
    assignees: [SAM],
    turn: SAM,
    lastDone: { at: "2026-12-03T23:00:00Z", byUserId: "alex", byDisplayName: "Alex" },
    actions: { ...NO_ACTIONS, canFlag: true },
  }),
]

const request: RequestItemView = {
  id: "request-plants",
  type: "HANDOFF",
  name: "Sam",
  initial: "S",
  title: "Water the plants",
  sentence: " asks if you can take Water the plants",
  detail: "Today by 5:00 PM",
  acceptLabel: "Take it",
}

export type HomePreviewScenario = "busy" | "all-done" | "no-chores" | "first" | "alone"

function dashboard(parts: Partial<HouseholdDashboard>): HouseholdDashboard {
  return {
    weekSummary: { completedCount: 9, totalCount: 16, completionPercentage: 56 },
    personalWeek: { assignedCount: 6, completedCount: 3 },
    today: [],
    thisWeek: [],
    overdue: [],
    householdJobs: [],
    jobsDoneToday: [],
    myWeeks: [],
    hasChores: true,
    memberCount: 5,
    ...parts,
  }
}

export function homePreviewData(scenario: HomePreviewScenario): {
  dashboard: HouseholdDashboard
  requests: RequestItemView[]
} {
  if (scenario === "first") {
    return {
      dashboard: dashboard({
        weekSummary: { completedCount: 0, totalCount: 0, completionPercentage: 0 },
        personalWeek: { assignedCount: 0, completedCount: 0 },
        hasChores: false,
        memberCount: 1,
      }),
      requests: [],
    }
  }
  if (scenario === "no-chores") {
    return {
      dashboard: dashboard({ thisWeek: upcoming, today: [], householdJobs: [] }),
      requests: [],
    }
  }
  if (scenario === "all-done") {
    const mine = [
      doneByYou("counters", "Wipe kitchen counters", "2026-12-04T13:40:00Z"),
      doneByYou("trash", "Take out trash", "2026-12-04T15:10:00Z"),
      doneByYou("shower", "Clean shower tub", "2026-12-04T18:59:40Z", "Bathroom"),
    ]
    return {
      dashboard: dashboard({ today: [...mine, ...houseRows], thisWeek: [...mine, ...upcoming] }),
      requests: [],
    }
  }
  if (scenario === "alone") {
    const mine = [
      chore("counters", "Wipe kitchen counters"),
      doneByYou("trash", "Take out trash", "2026-12-04T15:10:00Z"),
    ]
    return {
      dashboard: dashboard({
        today: mine,
        thisWeek: [...mine, upcoming[0], { ...upcoming[1], assignees: [PREVIEW_VIEWER] }],
        memberCount: 1,
      }),
      requests: [],
    }
  }
  const overdue = chore("shower", "Clean shower tub", {
    categoryName: "Bathroom",
    scheduledFor: "2026-12-03",
    dueAt: "2026-12-03T23:00:00Z",
    overdue: true,
  })
  const mine = [
    chore("counters", "Wipe kitchen counters"),
    doneByYou("stairs", "Vacuum stairs", "2026-12-04T14:40:00Z", "Living room"),
  ]
  return {
    dashboard: dashboard({
      today: [...mine, ...houseRows],
      thisWeek: [...mine, ...houseRows, ...upcoming],
      overdue: [overdue],
      householdJobs: jobs,
    }),
    requests: [request],
  }
}

/** Home's view model for a scenario, through the real adapter (tests and the preview). */
export function createHomePreviewViewModel(
  scenario: HomePreviewScenario,
  basics: { canManage: boolean; adding: boolean; error: string | null } = {
    canManage: true,
    adding: false,
    error: null,
  },
): HomeScreenViewModel {
  const data = homePreviewData(scenario)
  return createHomeApplicationViewModel({
    dashboard: data.dashboard,
    householdId: "preview",
    householdName: "The Common Room",
    householdTimezone: PREVIEW_TIME_ZONE,
    currentUserId: PREVIEW_VIEWER.userId,
    displayName: PREVIEW_VIEWER.displayName,
    notificationCount: 3,
    status: "loaded",
    errorMessage: null,
    refreshError: null,
    actionError: null,
    notificationCountError: null,
    completingIds: new Set(),
    pushHealth: { status: "healthy", reason: null, message: null },
    now: PREVIEW_NOW,
    basics,
    requests: data.requests,
  })
}
