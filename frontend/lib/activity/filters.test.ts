import { describe, expect, it } from "vitest"
import type { ActivityEvent } from "./api"
import { groupByDay } from "./days"
import { dateChip, earliestDay, NO_FILTERS, toQuery } from "./filters"

describe("activity filters", () => {
  it("turns a choice of dates into days, both included", () => {
    const days = (date: Parameters<typeof dateChip>[0]) => {
      const { from, to } = toQuery({ ...NO_FILTERS, date }, "2026-12-24")
      return [from, to]
    }
    expect(days(null)).toEqual([null, null])
    expect(days({ kind: "TODAY" })).toEqual(["2026-12-24", "2026-12-24"])
    expect(days({ kind: "LAST_7" })).toEqual(["2026-12-18", "2026-12-24"])
    expect(days({ kind: "LAST_30" })).toEqual(["2026-11-25", "2026-12-24"])
  })

  it("goes back 12 months, also from February 29", () => {
    expect(earliestDay("2026-12-24")).toBe("2025-12-24")
    expect(earliestDay("2028-02-29")).toBe("2027-02-28")
  })

  it("names chosen dates briefly", () => {
    const chip = (from: string, to: string) => dateChip({ kind: "DATES", from, to })
    expect(chip("2026-12-10", "2026-12-18")).toBe("Dec 10 to 18")
    expect(chip("2026-11-28", "2026-12-03")).toBe("Nov 28 to Dec 3")
    expect(chip("2026-12-10", "2026-12-10")).toBe("Dec 10")
  })

  it("groups by the household's day, with the year for an earlier one", () => {
    const row = (occurredAt: string) => ({
      id: occurredAt,
      events: [{ occurredAt } as ActivityEvent],
    })
    const days = groupByDay(
      [
        "2026-12-24T04:00:00Z",
        "2026-12-24T03:59:00Z",
        "2026-12-21T12:00:00Z",
        "2025-12-30T12:00:00Z",
      ].map(row),
      "America/Halifax",
      "2026-12-24",
    )
    expect(days.map(({ heading, date }) => [heading, date])).toEqual([
      ["Today", "Thu, Dec 24"],
      ["Yesterday", "Wed, Dec 23"],
      ["Mon, Dec 21", null],
      ["Tue, Dec 30, 2025", null],
    ])
  })
})
