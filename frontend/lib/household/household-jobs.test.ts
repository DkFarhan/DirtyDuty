import { describe, expect, it } from "vitest"
import type { AssignmentDTO } from "./chores"
import {
  deadlineWords,
  FLAG_REPEAT_WINDOW_MS,
  flagErrorWording,
  householdJobView,
  needsDoingLabel,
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
      deadlineLabel: "Due Mon by 8:00 PM",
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

  it("shows the last completion, who asked and Needs doing from the tap on", () => {
    const view = householdJobView(
      job({
        lastDone: {
          at: "2026-11-12T15:00:00Z",
          byUserId: "abu",
          byDisplayName: "Abubakar",
        },
        flag: { at: "2026-11-14T14:50:00Z", byUserId: "rub", byDisplayName: "Rubayet" },
        dueAt: "2026-11-15T14:50:00Z",
        deadlineFromFlag: true,
      }),
      "sam",
      "UTC",
      now,
    )
    expect(view.lastDoneLabel).toBe("Last done 2 days ago by Abubakar")
    expect(view.flagLabel).toBe("Rubayet asked 10 min ago")
    expect(view.flaggedAt).toBe("2026-11-14T14:50:00Z")
    expect(view.deadlineLabel).toBe("Needs doing by 2:50 PM tomorrow")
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
    ).toBe("Was due by 8:00 AM today")
  })

  it("words times in the household's time zone", () => {
    expect(deadlineWords("2026-11-15T01:00:00Z", "America/Halifax", now, "AS_NEEDED")).toBe(
      "by 9:00 PM today",
    )
    // "When needed" deadlines roll from the completion instant, seconds and all.
    expect(deadlineWords("2026-11-15T21:05:42.318Z", "America/Halifax", now, "AS_NEEDED")).toBe(
      "by 5:05 PM tomorrow",
    )
    expect(deadlineWords("2026-11-18T15:47:00Z", "America/Halifax", now, "AS_NEEDED")).toBe(
      "Wed by 11:47 AM",
    )
    expect(deadlineWords("2026-11-25T15:47:00Z", "America/Halifax", now, "AS_NEEDED")).toBe(
      "Wed, Nov 25 by 11:47 AM",
    )
    expect(deadlineWords("2026-11-12T15:47:00Z", "America/Halifax", now, "AS_NEEDED")).toBe(
      "Thu, Nov 12 by 11:47 AM",
    )
    // No time was set: its deadline is the end of the day, so only the day shows.
    expect(deadlineWords("2026-11-19T03:59:00Z", "America/Halifax", now, "AS_NEEDED")).toBe(
      "by Wed",
    )
    // The evening before the clocks go forward: 24 hours later is already the day after tomorrow.
    expect(
      deadlineWords(
        "2027-03-14T20:00:00Z",
        "America/Halifax",
        Date.parse("2027-03-14T03:30:00Z"),
        "AS_NEEDED",
      ),
    ).toBe("by 5:00 PM tomorrow")
    // A timed chore keeps its time; an all-day one (no time, or an open copy's 23:59) its day.
    const zone = "America/Halifax"
    expect(deadlineWords("2026-11-14T22:00:00Z", zone, now, "CALENDAR")).toBe("by 6:00 PM today")
    expect(deadlineWords("2026-11-15T22:00:00Z", zone, now)).toBe("by 6:00 PM tomorrow")
    expect(deadlineWords("2026-11-15T03:59:00Z", zone, now, "AFTER_COMPLETION")).toBe("today")
    expect(timeAgo("2026-11-14T14:59:40Z", now)).toBe("just now")
    expect(timeAgo("2026-11-13T15:00:00Z", now)).toBe("yesterday")
  })

  it("gives 12 hours in the optimistic flag, but never moves the deadline later", () => {
    const ben = { userId: "ben", displayName: "Ben" }
    const flagged = optimisticFlag(job({ dueAt: "2026-11-20T08:00:00Z" }), ben, now)
    expect(flagged.flag?.byUserId).toBe("ben")
    expect(flagged.dueAt).toBe(new Date(now + 12 * 60 * 60 * 1000).toISOString())
    expect(optimisticFlag(job({ dueAt: null }), ben, now).dueAt).toBe(flagged.dueAt)
    const sooner = "2026-11-14T20:00:00Z"
    expect(optimisticFlag(job({ dueAt: sooner }), ben, now)).toMatchObject({
      dueAt: sooner,
      deadlineFromFlag: true,
    })
    const early = optimisticFlag(
      job({ dueAt: "2026-11-14T08:00:00Z" }),
      {
        userId: "ben",
        displayName: "Ben",
      },
      now,
    )
    expect(early.dueAt).toBe("2026-11-14T08:00:00Z")
    // Asked for before, with more time than a tap gives now: it keeps that deadline.
    const waiting = job({ dueAt: "2026-11-15T12:00:00Z", deadlineFromFlag: true })
    expect(optimisticFlag(waiting, ben, now).dueAt).toBe("2026-11-15T12:00:00Z")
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

  it("says Needs doing in amber until that deadline, then Was due in coral", () => {
    const asked = job({ dueAt: "2026-11-15T02:00:00Z", deadlineFromFlag: true, flag })
    expect(householdJobView(asked, "alex", "UTC", now)).toMatchObject({
      needsDoing: true,
      overdue: false,
      deadlineLabel: "Needs doing by 2:00 AM tomorrow",
    })
    const late = householdJobView(asked, "alex", "UTC", Date.parse("2026-11-15T03:00:00Z"))
    expect(late).toMatchObject({ needsDoing: false, overdue: true })
    expect(late.deadlineLabel).toBe("Was due by 2:00 AM today")
  })

  it("names 11:59 PM when that is what the 12 hours gave", () => {
    const twelve = { ...flag, at: "2026-11-14T11:59:00Z" }
    const asked = job({
      dueAt: "2026-11-14T23:59:00Z",
      deadlineFromFlag: true,
      dueTimeFromFlag: true,
      flag: twelve,
    })
    expect(needsDoingLabel(asked, "UTC", now)).toBe("Needs doing by 11:59 PM today")
    // A second reminder changes when it was asked for, not where the time came from.
    const again = { ...asked, flag: { ...flag, at: "2026-11-14T14:00:00Z" } }
    expect(householdJobView(again, "alex", "UTC", now).deadlineLabel).toBe(
      "Needs doing by 11:59 PM today",
    )
    // Its own deadline, a day without a time, came sooner than the 12 hours.
    const own = { ...asked, dueTimeFromFlag: false }
    expect(needsDoingLabel(own, "UTC", now)).toBe("Needs doing today")
    // Tapped just now at 11:59 AM, before the server has answered.
    const noon = Date.parse("2026-11-14T11:59:00Z")
    const tapped = optimisticFlag(job(), { userId: "alex", displayName: "Alex" }, noon)
    expect(needsDoingLabel(tapped, "UTC", noon)).toBe("Needs doing by 11:59 PM today")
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

  it("reads Needs doing at once, unless it was already late", () => {
    const viewer = { userId: "alex", displayName: "Alex" }
    expect(optimisticFlag(job(), viewer, now).deadlineFromFlag).toBe(true)
    const earlier = job({ dueAt: "2026-11-14T13:00:00Z", overdue: true })
    expect(optimisticFlag(earlier, viewer, now).deadlineFromFlag).toBeFalsy()
  })
})
