import { describe, expect, it } from "vitest"
import { openProgressWeek } from "./open-week"

describe("openProgressWeek", () => {
  it("keeps last week open until Monday noon in the household's zone", () => {
    // Monday 8 March 2027.
    expect(openProgressWeek("UTC", new Date("2027-03-08T11:59:00Z"))).toBe("2027-03-01")
    expect(openProgressWeek("UTC", new Date("2027-03-08T12:00:00Z"))).toBe("2027-03-08")
    expect(openProgressWeek("UTC", new Date("2027-03-14T23:00:00Z"))).toBe("2027-03-08")
    // 11:30 UTC is 12:30 in Berlin: this week is already open there.
    expect(openProgressWeek("Europe/Berlin", new Date("2027-03-08T11:30:00Z"))).toBe("2027-03-08")
  })
})
