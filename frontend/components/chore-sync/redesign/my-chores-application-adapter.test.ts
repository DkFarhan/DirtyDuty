import { describe, expect, it } from "vitest"
import type { AssignmentDTO } from "@/lib/household/chores"
import { createMyChoresApplicationViewModel } from "./my-chores-application-adapter"

const ME = { userId: "user-1", displayName: "Alex" }
const SAM = { userId: "user-2", displayName: "Sam" }
const MATTHEW = { userId: "user-3", displayName: "Matthew" }
/** Friday, Dec 4, 2:00 PM in New York. */
const NOW = new Date("2026-12-04T19:00:00Z").getTime()
const ZONE = "America/New_York"

function assignment(id: string, overrides: Partial<AssignmentDTO> = {}): AssignmentDTO {
  return {
    id,
    householdId: "household-1",
    choreId: `chore-${id}`,
    categoryName: "Kitchen",
    categoryIcon: "🍽️",
    title: `Chore ${id}`,
    scheduledFor: "2026-12-04",
    dueAt: "2026-12-04T23:00:00Z",
    status: "PENDING",
    priority: "NORMAL",
    difficulty: 2,
    estimatedMinutes: 20,
    assignees: [ME],
    canComplete: true,
    completedAt: null,
    completedByDisplayName: null,
    overdue: false,
    ...overrides,
  }
}

function viewModel(upcoming: AssignmentDTO[], completed: AssignmentDTO[] = []) {
  return createMyChoresApplicationViewModel({
    upcoming,
    completed,
    currentUserId: ME.userId,
    currentUserName: ME.displayName,
    householdName: "The Common Room",
    householdTimezone: ZONE,
    householdId: "household-1",
    completingIds: new Set(),
    now: NOW,
    status: "loaded",
    errorMessage: null,
    refreshError: null,
    actionError: null,
  })
}

describe("My Chores application adapter", () => {
  it("shows a job that was late before someone asked for it as Overdue", () => {
    const job = assignment("bins", {
      kind: "AS_NEEDED",
      turn: ME,
      dueAt: "2026-12-04T17:00:00Z",
      overdue: true,
      flag: { at: "2026-12-04T18:30:00Z", byUserId: SAM.userId, byDisplayName: SAM.displayName },
    })
    expect(viewModel([job]).attentionChores[0]).toMatchObject({ tone: "overdue", surface: "job" })
  })

  it("counts a chore as overdue once its deadline has passed, before the server says so", () => {
    const model = viewModel([assignment("late", { dueAt: new Date(NOW - 1).toISOString() })])
    expect(model.attentionChores).toMatchObject([{ id: "late", tone: "overdue" }])
    expect(model.upcomingChores).toEqual([])
  })

  it("draws every Upcoming item as the Home chore card: due now, later days and cancelled", () => {
    const overdue = assignment("overdue", {
      scheduledFor: "2026-12-02",
      dueAt: "2026-12-03T04:00:00Z",
      overdue: true,
      assignees: [ME, SAM],
      estimatedMinutes: 60,
    })
    const today = assignment("today")
    const later = assignment("later", {
      scheduledFor: "2026-12-06",
      dueAt: "2026-12-06T22:00:00Z",
      originalDate: "2026-12-05",
      moved: true,
      priority: "HIGH",
      awayFrom: SAM,
    })
    const cancelled = assignment("cancelled", {
      status: "CANCELLED",
      scheduledFor: "2026-12-07",
      dueAt: "2026-12-07T23:00:00Z",
    })
    const model = viewModel([overdue, today, later, cancelled])

    expect(model.attentionChores[0]).toMatchObject({
      id: "overdue",
      tone: "overdue",
      detail: "Kitchen · About 60 min · with Sam",
    })
    expect(model.upcomingChores.map((chore) => [chore.id, chore.tone])).toEqual([
      ["today", "due"],
      ["later", "upcoming"],
      ["cancelled", "cancelled"],
    ])
    expect(model.upcomingChores[1]).toMatchObject({
      statusText: "Sun, Dec 6 · 5:00 PM",
      detail: "Kitchen · About 20 min · covering for Sam · High priority",
      card: { movedFrom: "moved from Sat", canComplete: true },
    })
    expect(model.upcomingChores[2].card.canComplete).toBe(false)
  })

  it("lists household jobs only on the viewer's turn", () => {
    const job = (id: string, turn: typeof ME) =>
      assignment(id, { kind: "AS_NEEDED", dueAt: null, assignees: [turn], turn })
    const model = viewModel([job("mine", ME), job("sams", SAM)])
    expect(model.householdJobs?.map((item) => [item.id, item.surface])).toEqual([["mine", "job"]])
    expect(model.upcomingChores).toEqual([])
  })

  it("groups Completed by day in household time, newest first, with who did it", () => {
    const done = (id: string, at: string, by: typeof ME, overrides: Partial<AssignmentDTO> = {}) =>
      assignment(id, {
        status: "COMPLETED",
        canComplete: false,
        completedAt: at,
        completedByDisplayName: by.displayName,
        completedByUserId: by.userId,
        ...overrides,
      })
    const model = viewModel(
      [],
      [
        done("tub", "2026-12-01T23:00:00Z", SAM, { categoryIcon: "🛁", categoryName: "Bathroom" }),
        done("microwave", "2026-12-04T14:40:00Z", ME),
        // 8:10 PM on Thursday in New York, already Friday in UTC.
        done("laundry", "2026-12-04T01:10:00Z", SAM, { categoryIcon: "🧺" }),
        done("organic", "2026-12-04T15:57:00Z", ME, { assignees: [MATTHEW] }),
      ],
    )

    expect(model.completedGroups?.map((group) => group.label)).toEqual([
      "Today",
      "Yesterday",
      "Tue, Dec 1",
    ])
    expect(model.completedGroups?.[0].chores).toMatchObject([
      { id: "organic", sub: "Done 10:57 AM · for Matthew" },
      { id: "microwave", sub: "Done 9:40 AM · Kitchen", categoryIcon: 4 },
    ])
    expect(model.completedGroups?.[1].chores).toMatchObject([
      { id: "laundry", sub: "Sam did it for you · 8:10 PM", categoryIcon: 3 },
    ])
    expect(model.completedGroups?.[2].chores[0]).toMatchObject({ id: "tub", categoryIcon: 6 })
    for (const chore of model.completedChores) expect(chore.sub).not.toMatch(/Alex/)
  })

  it("puts every overdue chore under Needs attention, oldest first, and only the rest below", () => {
    const late = (id: string, dueAt: string, overrides: Partial<AssignmentDTO> = {}) =>
      assignment(id, { scheduledFor: dueAt.slice(0, 10), dueAt, overdue: true, ...overrides })
    const lists = [
      assignment("today"),
      late("newest", "2026-12-04T15:00:00Z"),
      late("oldest", "2026-12-01T23:00:00Z"),
      late("job", "2026-12-02T23:00:00Z", { kind: "AS_NEEDED", turn: ME }),
      late("sams-job", "2026-12-02T23:00:00Z", { kind: "AS_NEEDED", assignees: [SAM], turn: SAM }),
    ]
    const model = viewModel(lists)
    expect(model.attentionChores.map(({ id }) => id)).toEqual(["oldest", "job", "newest"])
    expect(model.upcomingChores.map(({ id }) => id)).toEqual(["today"])
    expect(model.householdJobs).toEqual([])
  })

  it("labels Yesterday by the household calendar day near midnight across DST", () => {
    // 11:30 PM on Sunday, Nov 1, 2026 in New York, the day clocks fell back: 24 hours earlier
    // is still Nov 1 there, so subtracting a day from the instant would miss Saturday.
    const now = new Date("2026-11-02T04:30:00Z").getTime()
    const model = createMyChoresApplicationViewModel({
      upcoming: [],
      completed: [
        assignment("sat", {
          status: "COMPLETED",
          canComplete: false,
          completedAt: "2026-10-31T22:00:00Z",
          completedByDisplayName: ME.displayName,
          completedByUserId: ME.userId,
        }),
      ],
      currentUserId: ME.userId,
      householdName: "The Common Room",
      householdTimezone: ZONE,
      householdId: "household-1",
      completingIds: new Set(),
      now,
      status: "loaded",
      errorMessage: null,
      refreshError: null,
      actionError: null,
    })
    expect(model.completedGroups?.map((group) => group.label)).toEqual(["Yesterday"])
  })
})

describe("My Chores: a job whose deadline came from Needs doing (F53)", () => {
  const flagAt = "2026-12-04T18:30:00Z"
  const job = (deadlineFromFlag: boolean) =>
    assignment("bins", {
      kind: "AS_NEEDED",
      turn: ME,
      dueAt: deadlineFromFlag ? "2026-12-05T06:30:00Z" : "2026-12-04T17:00:00Z",
      overdue: !deadlineFromFlag,
      deadlineFromFlag,
      flag: { at: flagAt, byUserId: ME.userId, byDisplayName: ME.displayName },
    })

  it("shows the job card as amber Needs doing, and Overdue otherwise", () => {
    expect(viewModel([job(true)]).householdJobs?.[0]).toMatchObject({
      tone: "needs",
      statusText: "Needs doing by 1:30 AM tomorrow",
      detail: "You asked 30 min ago",
    })
    expect(viewModel([job(false)]).attentionChores[0].tone).toBe("overdue")
  })

  it("says Needs doing on a job a housemate asked for, still in the asked amber", () => {
    const asked = { ...job(true), flag: { at: flagAt, byUserId: SAM.userId, byDisplayName: "Sam" } }
    expect(viewModel([asked]).householdJobs?.[0]).toMatchObject({
      tone: "asked",
      statusText: "Needs doing by 1:30 AM tomorrow",
      detail: "Sam asked 30 min ago",
    })
  })
})
