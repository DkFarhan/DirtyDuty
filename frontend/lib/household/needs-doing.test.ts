import { describe, expect, it } from "vitest"
import { isNeedsDoingDue } from "./needs-doing"

describe("isNeedsDoingDue", () => {
  it("is true only for an open job the server says got its deadline from Needs doing", () => {
    expect(isNeedsDoingDue({ status: "PENDING", deadlineFromFlag: true })).toBe(true)
    expect(isNeedsDoingDue({ status: "PENDING", deadlineFromFlag: false })).toBe(false)
    expect(isNeedsDoingDue({ status: "PENDING" })).toBe(false)
    expect(isNeedsDoingDue({ status: "COMPLETED", deadlineFromFlag: true })).toBe(false)
    expect(isNeedsDoingDue({ status: "SKIPPED", deadlineFromFlag: true })).toBe(false)
  })
})
