import { describe, expect, it } from "vitest"
import { isNeedsDoingDue, isNeedsDoingLate } from "./needs-doing"

const now = Date.parse("2026-12-04T19:00:00Z")
const asked = {
  status: "PENDING",
  dueAt: "2026-12-05T07:00:00Z",
  overdue: false,
  deadlineFromFlag: true,
} as const

describe("isNeedsDoingDue", () => {
  it("is true for an open job asked for with Needs doing, until its deadline", () => {
    expect(isNeedsDoingDue(asked, now)).toBe(true)
    expect(isNeedsDoingLate(asked, now)).toBe(false)
    // By the clock, before the server has said so.
    expect(isNeedsDoingDue(asked, now + 13 * 60 * 60 * 1000)).toBe(false)
    expect(isNeedsDoingLate(asked, now + 13 * 60 * 60 * 1000)).toBe(true)
    expect(isNeedsDoingDue({ ...asked, overdue: true }, now)).toBe(false)
  })

  it("is false for any other job", () => {
    for (const other of [
      { deadlineFromFlag: false },
      { deadlineFromFlag: undefined },
      { status: "COMPLETED" as const },
      { status: "SKIPPED" as const },
    ]) {
      expect(isNeedsDoingDue({ ...asked, ...other }, now)).toBe(false)
      expect(isNeedsDoingLate({ ...asked, ...other, overdue: false }, now)).toBe(false)
    }
  })
})
