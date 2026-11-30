import { describe, expect, it } from "vitest"
import { finishedLine } from "./thanks"

describe("finishedLine", () => {
  it("says yesterday on a normal day", () => {
    expect(
      finishedLine(
        "Washroom",
        "2026-11-29T15:00:00Z",
        "America/New_York",
        false,
        new Date("2026-11-30T14:00:00Z"),
      ),
    ).toBe("Washroom, done yesterday on time")
  })

  it("says yesterday just after midnight following a 23-hour DST-start day", () => {
    // March 8, 2026 is 23 hours long in New York; 00:30 EDT on March 9 is 04:30Z, and 24 hours
    // before that is still March 7 there.
    expect(
      finishedLine(
        "Dishes",
        "2026-03-08T16:00:00Z",
        "America/New_York",
        null,
        new Date("2026-03-09T04:30:00Z"),
      ),
    ).toBe("Dishes, done yesterday")
  })
})
