import { describe, expect, it } from "vitest"
import type { AssignmentDTO, HouseholdDashboard } from "@/lib/household/chores"
import { WEEK_SUMMARY_TEMPLATES } from "../week-summary"
import { createHomeApplicationViewModel } from "./home-application-adapter"

const userId = "user-1"

function assignment(
  id: string,
  scheduledFor: string,
  overrides: Partial<AssignmentDTO> = {},
): AssignmentDTO {
  return {
    id,
    householdId: "household-1",
    choreId: `chore-${id}`,
    categoryName: "Kitchen",
    categoryIcon: "🍽️",
    title: `Chore ${id}`,
    scheduledFor,
    dueAt: `${scheduledFor.slice(0, 10)}T18:00:00Z`,
    status: "PENDING",
    priority: "NORMAL",
    difficulty: 2,
    estimatedMinutes: 20,
    assignees: [{ userId, displayName: "Alex" }],
    canComplete: true,
    completedAt: null,
    completedByDisplayName: null,
    overdue: false,
    ...overrides,
  }
}

const pushHealth = { status: "disabled", reason: null, message: null } as const

describe("Home application adapter", () => {
  it("counts a chore as overdue, not due today, from the moment its deadline passes", () => {
    const chore = assignment("trash", "2026-10-28")
    const counts = (now: string) => {
      const { personalWeek, yoursToday } = createHomeApplicationViewModel({
        dashboard: {
          weekSummary: { completedCount: 0, totalCount: 1, completionPercentage: 0 },
          today: [chore],
          thisWeek: [chore],
          overdue: [],
        },
        householdId: "household-1",
        householdName: "The Common Room",
        householdTimezone: "UTC",
        currentUserId: userId,
        displayName: "Alex",
        notificationCount: 0,
        status: "loaded",
        errorMessage: null,
        refreshError: null,
        actionError: null,
        notificationCountError: null,
        completingIds: new Set(),
        pushHealth,
        now: new Date(now),
      })
      const card = yoursToday.items[0]
      return [personalWeek.dueTodayCount, personalWeek.overdueCount, "tone" in card && card.tone]
    }
    expect(counts("2026-10-28T18:00:00Z")).toEqual([1, 0, "due"])
    expect(counts("2026-10-28T18:00:00.001Z")).toEqual([0, 1, "overdue"])
  })

  it("maps real summaries, every overdue item, today statuses, and grouped future assignments", () => {
    const today = assignment("today", "2026-10-28T18:00:00Z")
    const completed = assignment("done", "2026-10-26T18:00:00Z", {
      status: "COMPLETED",
      canComplete: false,
      completedByDisplayName: "Alex",
    })
    const overdueA = assignment("late-a", "2026-10-25T18:00:00Z", { overdue: true })
    const overdueB = assignment("late-b", "2026-10-26T18:00:00Z", { overdue: true })
    const tomorrow = assignment("tomorrow", "2026-10-29T18:00:00Z")
    const friday = assignment("friday", "2026-10-30T18:00:00Z", {
      categoryName: "Trash",
      categoryIcon: "🗑️",
    })
    const dashboard: HouseholdDashboard = {
      weekSummary: { completedCount: 4, totalCount: 8, completionPercentage: 50 },
      today: [completed, today],
      thisWeek: [today, completed, overdueA, overdueB, tomorrow, friday],
      overdue: [overdueA, overdueB],
    }

    const viewModel = createHomeApplicationViewModel({
      dashboard,
      householdId: "household-1",
      householdName: "The Common Room",
      householdTimezone: "America/Sao_Paulo",
      currentUserId: userId,
      displayName: "Alex",
      notificationCount: 7,
      status: "loaded",
      errorMessage: null,
      refreshError: null,
      actionError: null,
      notificationCountError: null,
      completingIds: new Set(["household-1:today"]),
      pushHealth,
      now: new Date("2026-10-28T15:00:00Z"),
    })

    expect(viewModel.householdWeek).toEqual({ completedCount: 4, totalCount: 8 })
    expect(viewModel.personalWeek).toMatchObject({
      assignedCount: 6,
      completedCount: 1,
      dueTodayCount: 1,
      overdueCount: 2,
    })
    expect(viewModel.greeting).toBe("Good afternoon,")
    expect(viewModel.dateLabel).toBe("Wednesday, October 28")
    // Yours today: overdue first (oldest first), then due today, then done.
    expect(
      viewModel.yoursToday.items.map((item) => (item.kind === "chore" ? item.id : item.id)),
    ).toEqual(["late-a", "late-b", "today", "done"])
    expect(viewModel.yoursToday.label).toBe("3 LEFT")
    const due = viewModel.yoursToday.items[2]
    expect(due.kind === "chore" && due.card).toMatchObject({ canComplete: true, completing: true })
    expect(viewModel.yoursToday.items[3]).toMatchObject({ done: true, canUndo: false })
    expect(viewModel.upcomingGroups?.map((group) => group.chores.map(({ id }) => id))).toEqual([
      ["tomorrow"],
      ["friday"],
    ])
    expect(viewModel.notificationCount).toBe(7)
  })

  it("takes the week's Assigned and Completed from the server's completer-based credit", () => {
    // Alex's chore that someone else did: listed for Alex this week, but the credit is theirs.
    const doneByOther = assignment("done-by-ben", "2026-10-27T18:00:00Z", {
      status: "COMPLETED",
      canComplete: false,
      completedByDisplayName: "Ben",
    })
    const overdue = assignment("late", "2026-10-26T18:00:00Z", { overdue: true })
    const dueToday = assignment("today", "2026-10-28T18:00:00Z")
    const dashboard: HouseholdDashboard = {
      weekSummary: { completedCount: 3, totalCount: 5, completionPercentage: 60 },
      // The server counts what Alex completed this week, whoever it was planned for.
      personalWeek: { assignedCount: 5, completedCount: 2 },
      today: [dueToday],
      thisWeek: [doneByOther, overdue, dueToday],
      overdue: [overdue],
    }

    const viewModel = createHomeApplicationViewModel({
      dashboard,
      householdId: "household-1",
      householdName: "The Common Room",
      householdTimezone: "UTC",
      currentUserId: userId,
      displayName: "Alex",
      notificationCount: 0,
      status: "loaded",
      errorMessage: null,
      refreshError: null,
      actionError: null,
      notificationCountError: null,
      completingIds: new Set(),
      pushHealth,
      now: new Date("2026-10-28T15:00:00Z"),
    })

    expect(viewModel.personalWeek).toMatchObject({
      assignedCount: 5,
      completedCount: 2,
      // Due today and Overdue still follow deadlines.
      dueTodayCount: 1,
      overdueCount: 1,
    })
    expect(viewModel.householdWeek).toEqual({ completedCount: 3, totalCount: 5 })
  })

  it("counts a When needed job on your turn, so Home never says you're clear while Yours today lists it", () => {
    const ben = { userId: "user-2", displayName: "Ben" }
    const yourTurn = assignment("bins", "2026-10-28T09:00:00Z", {
      kind: "AS_NEEDED",
      assignees: [{ userId, displayName: "Alex" }, ben],
      turn: { userId, displayName: "Alex" },
    })
    const bensTurn = assignment("towels", "2026-10-28T09:00:00Z", {
      kind: "AS_NEEDED",
      assignees: [{ userId, displayName: "Alex" }, ben],
      turn: ben,
    })
    const viewModel = createHomeApplicationViewModel({
      dashboard: {
        weekSummary: { completedCount: 0, totalCount: 0, completionPercentage: 0 },
        personalWeek: { assignedCount: 0, completedCount: 0 },
        today: [],
        thisWeek: [],
        overdue: [],
        householdJobs: [yourTurn, bensTurn],
      },
      householdId: "household-1",
      householdName: "The Common Room",
      householdTimezone: "UTC",
      currentUserId: userId,
      displayName: "Alex",
      notificationCount: 0,
      status: "loaded",
      errorMessage: null,
      refreshError: null,
      actionError: null,
      notificationCountError: null,
      completingIds: new Set(),
      pushHealth,
      now: new Date("2026-10-28T15:00:00Z"),
    })

    expect(viewModel.yoursToday.items.length).toBeGreaterThan(0)
    expect(viewModel.personalWeek.dueTodayCount).toBe(1)
    const clearTitles = WEEK_SUMMARY_TEMPLATES.NO_ASSIGNMENTS.map(({ title }) => title)
    expect(clearTitles).not.toContain(viewModel.personalWeek.title)
  })

  it("counts a When needed job on your turn only when it is part of your day", () => {
    const me = { userId, displayName: "Alex" }
    const read = (overrides: Partial<AssignmentDTO>, now: string) => {
      const viewModel = createHomeApplicationViewModel({
        dashboard: {
          weekSummary: { completedCount: 0, totalCount: 0, completionPercentage: 0 },
          personalWeek: { assignedCount: 0, completedCount: 0 },
          today: [],
          thisWeek: [],
          overdue: [],
          householdJobs: [
            assignment("bins", "2026-10-28", { kind: "AS_NEEDED", turn: me, ...overrides }),
          ],
        },
        householdId: "household-1",
        householdName: "The Common Room",
        householdTimezone: "America/Halifax",
        currentUserId: userId,
        displayName: "Alex",
        notificationCount: 0,
        status: "loaded",
        errorMessage: null,
        refreshError: null,
        actionError: null,
        notificationCountError: null,
        completingIds: new Set(),
        pushHealth,
        now: new Date(now),
      })
      const { personalWeek, yoursToday, jobsSummary } = viewModel
      return [
        personalWeek.dueTodayCount,
        personalWeek.overdueCount,
        yoursToday.label,
        jobsSummary?.count ?? 0,
      ]
    }
    const day = "2026-10-28T15:00:00Z"
    const flag = { at: "2026-10-28T14:00:00Z", byUserId: "user-2", byDisplayName: "Ben" }
    // Due on Thursday the 29th in Halifax: it moves over at midnight there, not at midnight UTC.
    const thursday = { dueAt: "2026-10-30T01:00:00Z" }
    expect(read(thursday, "2026-10-29T02:59:59Z")).toEqual([0, 0, "0 LEFT", 1])
    expect(read(thursday, "2026-10-29T03:00:00Z")).toEqual([1, 0, "1 LEFT", 0])
    // Asked for: today's, even though the 12 hours end tomorrow.
    const asked = { dueAt: "2026-10-29T03:30:00Z", flag, deadlineFromFlag: true }
    expect(read(asked, day)).toEqual([1, 0, "1 LEFT", 0])
    expect(read({ dueAt: "2026-10-27T20:00:00Z", overdue: true }, day)).toEqual([0, 1, "1 LEFT", 0])
    // Without a deadline it is never due before someone asks.
    expect(read({ dueAt: null }, day)).toEqual([0, 0, "0 LEFT", 1])
  })

  it("keeps unavailable dashboards empty and maps push actions without changing API state", () => {
    const viewModel = createHomeApplicationViewModel({
      dashboard: null,
      householdId: null,
      householdName: "Your household",
      householdTimezone: "UTC",
      currentUserId: userId,
      displayName: "Alex",
      notificationCount: 0,
      status: "error",
      errorMessage: "Dashboard unavailable.",
      refreshError: null,
      actionError: null,
      notificationCountError: null,
      completingIds: new Set(),
      pushHealth: {
        status: "attention",
        reason: "sync-required",
        message: "Sync this browser to restore reminders.",
      },
      now: new Date("2026-10-28T15:00:00Z"),
    })

    expect(viewModel.status).toBe("error")
    expect(viewModel.errorMessage).toBe("Dashboard unavailable.")
    expect(viewModel.householdWeek).toEqual({ completedCount: 0, totalCount: 0 })
    expect(viewModel.pushNotice).toMatchObject({
      heading: "Notifications need attention",
      actionLabel: "Sync this browser",
    })
  })

  it.each([
    {
      reason: "permission-denied",
      message: "Allow notifications in your browser settings, then check again.",
      heading: "Notification permission is blocked",
      actionLabel: "View permission help",
    },
    {
      reason: "check-failed",
      message: "Push health could not be checked right now.",
      heading: "Push status could not be checked",
      actionLabel: "Retry check",
    },
    {
      reason: "sync-required",
      message: "Sync this browser to restore reminders.",
      heading: "Notifications need attention",
      actionLabel: "Sync this browser",
    },
  ] as const)(
    "maps the $reason notification warning",
    ({ reason, message, heading, actionLabel }) => {
      const viewModel = createHomeApplicationViewModel({
        dashboard: null,
        householdId: null,
        householdName: "Your household",
        householdTimezone: "UTC",
        currentUserId: userId,
        displayName: "Alex",
        notificationCount: 0,
        status: "loaded",
        errorMessage: null,
        refreshError: null,
        actionError: null,
        notificationCountError: null,
        completingIds: new Set(),
        pushHealth: { status: "attention", reason, message },
        now: new Date("2026-10-28T15:00:00Z"),
      })

      expect(viewModel.pushNotice).toEqual({ heading, message, actionLabel })
    },
  )
})

describe("what failed to load", () => {
  const offline = "Unable to connect to DirtyDuty. Please try again."
  const messages = (failed: Partial<Parameters<typeof createHomeApplicationViewModel>[0]>) => {
    const shown = createHomeApplicationViewModel({
      dashboard: null,
      householdId: null,
      householdName: "Your household",
      householdTimezone: "UTC",
      currentUserId: userId,
      displayName: "Alex",
      notificationCount: 0,
      status: "loaded",
      errorMessage: null,
      refreshError: null,
      actionError: null,
      notificationCountError: null,
      completingIds: new Set(),
      pushHealth: { status: "healthy", reason: null, message: null },
      now: new Date("2026-10-28T15:00:00Z"),
      ...failed,
    })
    return Object.entries({
      home: shown.status === "error" && shown.errorMessage,
      refresh: shown.refreshError,
      count: shown.notificationCountError,
      board: shown.boardError,
      push: shown.pushNotice?.heading,
    })
      .filter(([, message]) => message)
      .map(([part]) => part)
  }
  const checkFailed = {
    status: "attention",
    reason: "check-failed",
    message: offline,
  } as const

  it("says it once when Home can't load or several parts failed, and at the part when only one did", () => {
    const parts = {
      notificationCountError: "Count.",
      boardError: "Board.",
      pushHealth: checkFailed,
    }
    expect(messages({ status: "error", errorMessage: offline, ...parts })).toEqual(["home"])
    expect(messages({ status: "loading", ...parts })).toEqual([])
    expect(messages({ refreshError: offline, ...parts })).toEqual(["refresh"])
    expect(messages({ notificationCountError: "Count.", boardError: "Board." })).toEqual([
      "refresh",
    ])
    expect(messages({ notificationCountError: "Count." })).toEqual(["count"])
    expect(messages({ boardError: "Board." })).toEqual(["board"])
    expect(messages({ pushHealth: checkFailed })).toEqual(["push"])
    // Something to do about notifications is no failed load: it stays.
    expect(
      messages({
        status: "error",
        errorMessage: offline,
        pushHealth: { status: "attention", reason: "permission-denied", message: "Allow them." },
      }),
    ).toEqual(["home", "push"])
  })
})

describe("request errors", () => {
  const request = {
    id: "q1",
    type: "HANDOFF" as const,
    name: "Sam",
    initial: "S",
    title: "Water plants",
    sentence: " asks if you can take Water plants",
    detail: "Today by 5:00 PM",
    acceptLabel: "Take it" as const,
  }
  function viewModelWith(
    requestError: { requestId: string | null; message: string },
    requests = [request],
  ) {
    return createHomeApplicationViewModel({
      dashboard: {
        weekSummary: { completedCount: 0, totalCount: 0, completionPercentage: 0 },
        today: [],
        thisWeek: [],
        overdue: [],
      },
      householdId: "household-1",
      householdName: "Home",
      householdTimezone: "UTC",
      currentUserId: userId,
      displayName: "Alex",
      notificationCount: 0,
      status: "loaded",
      errorMessage: null,
      refreshError: null,
      actionError: null,
      notificationCountError: null,
      completingIds: new Set(),
      pushHealth: { status: "healthy", reason: null, message: null },
      requests,
      requestError,
      now: new Date("2026-10-28T15:00:00Z"),
    })
  }

  it("shows an error with no request to sit on (a 409 that removed it) in the notice", () => {
    const viewModel = viewModelWith({ requestId: null, message: "Sam already took it back." }, [])
    expect(viewModel.actionError).toBe("Sam already took it back.")
  })

  it("keeps a request's own error on that request", () => {
    const viewModel = viewModelWith({ requestId: "q1", message: "Couldn't take it." })
    expect(viewModel.actionError).toBeUndefined()
    expect(viewModel.yoursToday?.items[0]).toMatchObject({ id: "q1", error: "Couldn't take it." })
  })
})
