import { describe, expect, it } from "vitest"
import { completionCountsInOpenWeek, openProgressWeek } from "./open-week"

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

describe("completionCountsInOpenWeek", () => {
  const wednesday = new Date("2027-03-10T15:00:00Z")

  it("counts a chore due in the open week and not one due in another week", () => {
    const due = (dueAt: string) => ({ dueAt, scheduledFor: dueAt.slice(0, 10) })
    expect(completionCountsInOpenWeek(due("2027-03-09T18:00:00Z"), "UTC", wednesday)).toBe(true)
    expect(completionCountsInOpenWeek(due("2027-03-16T18:00:00Z"), "UTC", wednesday)).toBe(false)
    expect(completionCountsInOpenWeek(due("2027-03-05T18:00:00Z"), "UTC", wednesday)).toBe(false)
  })

  it("counts a deadline-free When-needed job in the week open when it is done", () => {
    const job = { dueAt: null, scheduledFor: "2027-03-08", kind: "AS_NEEDED" as const }
    expect(completionCountsInOpenWeek(job, "UTC", new Date("2027-03-08T09:00:00Z"))).toBe(true)
  })
})
