import { describe, expect, it } from "vitest"
import { dayIn, steadyTimeZone } from "../e2e/support/time-zone"

// Lives here, not in e2e/: Playwright would pick it up there, and Vitest skips that folder.
const MINUTE = 60_000

function clockIn(timeZone: string, at: Date) {
  return new Intl.DateTimeFormat("en-GB", { timeZone, timeStyle: "short" }).format(at)
}

function expectSteady(now: Date) {
  const zone = steadyTimeZone(now)
  const label = `${now.toISOString()} in ${zone}`
  expect(clockIn(zone, now), label).toMatch(/^10:/)
  // Twelve hours on it is still the same day, and before the 23:30 due time.
  const later = new Date(now.getTime() + 12 * 60 * MINUTE)
  expect(dayIn(zone, later), label).toBe(dayIn(zone, now))
  expect(clockIn(zone, later) < "23:30", label).toBe(true)
}

describe("the e2e suite's time zone", () => {
  it.each(Array.from({ length: 24 }, (_, hour) => hour))(
    "is mid-morning for a run that starts at %i:00-%i:59 UTC",
    (hour) => {
      for (const minute of [0, 15, 29, 30, 45, 59]) {
        expectSteady(new Date(Date.UTC(2026, 11, 26, hour, minute, 59)))
      }
    },
  )

  it.each([
    ["Toronto, winter", "2026-12-26T04:30:00Z"],
    ["Toronto, summer", "2026-07-01T03:30:00Z"],
    ["UTC", "2026-12-31T23:30:00Z"],
  ])("is mid-morning through 23:30-00:00 in %s", (_, start) => {
    for (let minute = 0; minute <= 30; minute++) {
      expectSteady(new Date(Date.parse(start) + minute * MINUTE))
    }
  })
})
