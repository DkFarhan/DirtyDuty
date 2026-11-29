import { describe, expect, it } from "vitest"
import { orbForWeeks } from "./orbs"

describe("orbForWeeks", () => {
  it.each([
    [0, null, { orb: "spark", weeks: 1 }],
    [1, { orb: "spark", weeks: 1 }, { orb: "kindle", weeks: 2 }],
    [3, { orb: "kindle", weeks: 2 }, { orb: "steadfast", weeks: 4 }],
    [4, { orb: "steadfast", weeks: 4 }, { orb: "unbroken", weeks: 8 }],
    [52, { orb: "eternal", weeks: 52 }, null],
    [104, { orb: "eternal", weeks: 52 }, null],
  ])("at %i weeks", (weeks, current, next) => {
    expect(orbForWeeks(weeks)).toEqual({ current, next })
  })
})
