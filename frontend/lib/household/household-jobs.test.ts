import { describe, expect, it } from "vitest"
import type { AssignmentDTO } from "./chores"
import {
  deadlineWords,
  FLAG_REPEAT_WINDOW_MS,
  flagErrorWording,
  householdJobView,
  optimisticFlag,
  timeAgo,
} from "./household-jobs"

const now = Date.parse("2026-11-14T15:00:00Z")

function job(overrides: Partial<AssignmentDTO> = {}): AssignmentDTO {
  return {
    id: "garbage",
    householdId: "home",
    choreId: "chore",
    categoryName: null,
    categoryIcon: null,
    title: "Garbage",
    scheduledFor: "2026-11-16",
    dueAt: "2026-11-16T20:00:00Z",
    status: "PENDING",
    priority: "NORMAL",
    difficulty: 1,
    estimatedMinutes: null,
    assignees: [{ userId: "sam", displayName: "Sam" }],
    canComplete: true,
    completedAt: null,
    completedByDisplayName: null,
    overdue: false,
    kind: "AS_NEEDED",
    turn: { userId: "sam", displayName: "Sam" },
    lastDone: null,
    flag: null,
    actions: {
      canMove: false,
      canSkip: false,
      canUnskip: false,
      canReassign: false,
      moveEarliest: null,
      moveLatest: null,
      maxAssignees: 1,
      canFlag: true,
    },
    ...overrides,
  }
}

describe("household job cards", () => {
  it("says whose turn it is and labels the complete button for that person", () => {
    expect(householdJobView(job(), "sam", "UTC", now)).toMatchObject({
      turnLabel: "Your turn",
      yourTurn: true,
      completeLabel: "I did it",
      lastDoneLabel: "Not done yet",
      deadlineLabel: "Due by Mon",
      canFlag: true,
    })
    expect(householdJobView(job(), "ana", "UTC", now)).toMatchObject({
      turnLabel: "Sam's turn",
      yourTurn: false,
      completeLabel: "I did it",
    })
    expect(householdJobView(job({ canComplete: false }), "ben", "UTC", now).completeLabel).toBe(
      null,
    )
  })

  it("shows the last completion, who asked and Due now while flagged", () => {
    const view = householdJobView(
      job({
        lastDone: {
          at: "2026-11-12T15:00:00Z",
          byUserId: "abu",
          byDisplayName: "Abubakar",
        },
        flag: { at: "2026-11-14T14:50:00Z", byUserId: "rub", byDisplayName: "Rubayet" },
      }),
      "sam",
      "UTC",
      now,
    )
    expect(view.lastDoneLabel).toBe("Last done 2 days ago by Abubakar")
    expect(view.flagLabel).toBe("Rubayet asked 10 min ago")
    expect(view.flaggedAt).toBe("2026-11-14T14:50:00Z")
    expect(view.deadlineLabel).toBe("Due now")
    const mine = householdJobView(
      job({ flag: { at: "2026-11-14T14:55:00Z", byUserId: "ana", byDisplayName: "Ana" } }),
      "ana",
      "UTC",
      now,
    )
    expect(mine.flagLabel).toBe("You asked 5 min ago")
  })

  it("has no deadline line without a backstop, and words overdue deadlines", () => {
    expect(householdJobView(job({ dueAt: null }), "sam", "UTC", now).deadlineLabel).toBeNull()
    expect(
      householdJobView(job({ dueAt: "2026-11-14T08:00:00Z", overdue: true }), "sam", "UTC", now)
        .deadlineLabel,
    ).toBe("Was due today")
  })

  it("words times in the household's time zone", () => {
    // A backstop is a day, never a clock time (F54).
    expect(deadlineWords("2026-11-15T01:00:00Z", "America/Halifax", now, "AS_NEEDED")).toBe("today")
    // "When needed" deadlines roll from the completion instant, seconds and all.
    expect(deadlineWords("2026-11-15T21:05:42.318Z", "America/Halifax", now, "AS_NEEDED")).toBe(
      "tomorrow",
    )
    expect(deadlineWords("2026-11-18T15:47:00Z", "America/Halifax", now, "AS_NEEDED")).toBe(
      "by Wed",
    )
    expect(deadlineWords("2026-11-25T15:47:00Z", "America/Halifax", now, "AS_NEEDED")).toBe(
      "by Wed, Nov 25",
    )
    expect(deadlineWords("2026-11-12T15:47:00Z", "America/Halifax", now, "AS_NEEDED")).toBe(
      "Thu, Nov 12",
    )
    // A timed chore keeps its time; an all-day one (no time, or an open copy's 23:59) its day.
    const zone = "America/Halifax"
    expect(deadlineWords("2026-11-14T22:00:00Z", zone, now, "CALENDAR")).toBe("by 6:00 PM today")
    expect(deadlineWords("2026-11-15T22:00:00Z", zone, now)).toBe("by 6:00 PM tomorrow")
    expect(deadlineWords("2026-11-15T03:59:00Z", zone, now, "AFTER_COMPLETION")).toBe("today")
    expect(timeAgo("2026-11-14T14:59:40Z", now)).toBe("just now")
    expect(timeAgo("2026-11-13T15:00:00Z", now)).toBe("yesterday")
  })

  it("pulls the deadline forward in the optimistic flag, but never pushes it later", () => {
    const flagged = optimisticFlag(job(), { userId: "ben", displayName: "Ben" }, now)
    expect(flagged.flag?.byUserId).toBe("ben")
    expect(flagged.dueAt).toBe(new Date(now).toISOString())
    const early = optimisticFlag(
      job({ dueAt: "2026-11-14T08:00:00Z" }),
      {
        userId: "ben",
        displayName: "Ben",
      },
      now,
    )
    expect(early.dueAt).toBe("2026-11-14T08:00:00Z")
  })
})

describe("the Needs doing button and its 2-hour window", () => {
  const flaggedAt = (minutesAgo: number) => new Date(now - minutesAgo * 60_000).toISOString()

  it("offers Needs doing when it is someone else's turn and nobody has asked", () => {
    expect(householdJobView(job(), "ana", "UTC", now).reminder).toEqual({ state: "needs-doing" })
  })

  it("shows Reminder sent with the remind-again time inside the window, in the household zone", () => {
    const flagged = job({ flag: { at: flaggedAt(5), byUserId: "ana", byDisplayName: "Ana" } })
    expect(householdJobView(flagged, "ana", "America/Halifax", now).reminder).toEqual({
      state: "reminder-sent",
      remindAgainAt: now - 5 * 60_000 + FLAG_REPEAT_WINDOW_MS,
      remindAgainLabel: "You can remind again at 12:55 PM",
    })
    // Someone else's flag blocks a repeat too.
    expect(householdJobView(flagged, "ben", "UTC", now).reminder?.state).toBe("reminder-sent")
  })

  it("offers Remind again once the window has ended", () => {
    const flagged = job({ flag: { at: flaggedAt(120), byUserId: "ana", byDisplayName: "Ana" } })
    expect(householdJobView(flagged, "ana", "UTC", now).reminder).toEqual({
      state: "remind-again",
    })
  })

  it("never offers a reminder to whoever's turn it is", () => {
    expect(householdJobView(job(), "sam", "UTC", now).reminder).toBeNull()
    expect(
      householdJobView(
        job({ flag: { at: flaggedAt(5), byUserId: "ana", byDisplayName: "Ana" } }),
        "sam",
        "UTC",
        now,
      ).reminder,
    ).toBeNull()
  })

  it("words the server's repeat-flag conflict as Already asked", () => {
    expect(flagErrorWording("Already flagged at 3:10 PM.")).toBe("Already asked at 3:10 PM.")
    expect(flagErrorWording("This chore is already done.")).toBe("This chore is already done.")
  })
})

describe("categoryWithRepeat", () => {
  it("adds the interval summary to After it's done chores only", async () => {
    const { categoryWithRepeat } = await import("./household-jobs")
    expect(
      categoryWithRepeat(
        job({
          kind: "AFTER_COMPLETION",
          categoryName: "Floors",
          repeat: { intervalCount: 3, intervalUnit: "DAY", backstopDays: null, dueTime: null },
        }),
      ),
    ).toBe("Floors · Every 3 days after it's done")
    expect(categoryWithRepeat(job({ kind: "CALENDAR", categoryName: null }))).toBe("Chore")
  })
})

describe("householdJobView: a deadline set by Needs doing (F53)", () => {
  const flagAt = "2026-11-14T14:00:00Z"
  const flag = { at: flagAt, byUserId: "kazi", byDisplayName: "Kazi" }

  it("says Needs doing in amber instead of Was due in coral", () => {
    const view = householdJobView(
      job({ dueAt: flagAt, overdue: true, deadlineFromFlag: true, flag }),
      "alex",
      "UTC",
      now,
    )
    expect(view).toMatchObject({ needsDoing: true, overdue: false, deadlineLabel: "Needs doing" })
  })

  it("keeps Was due when the planned deadline was earlier", () => {
    const view = householdJobView(
      job({ dueAt: "2026-11-14T13:00:00Z", overdue: true, deadlineFromFlag: false, flag }),
      "alex",
      "UTC",
      now,
    )
    expect(view.needsDoing).toBe(false)
    expect(view.overdue).toBe(true)
    expect(view.deadlineLabel).toMatch(/^Was due /)
  })

  it("expects the flag's deadline when Needs doing pulls it forward", () => {
    const viewer = { userId: "alex", displayName: "Alex" }
    expect(optimisticFlag(job(), viewer, now).deadlineFromFlag).toBe(true)
    const earlier = job({ dueAt: "2026-11-14T13:00:00Z", overdue: true })
    expect(optimisticFlag(earlier, viewer, now).deadlineFromFlag).toBeFalsy()
  })
})
