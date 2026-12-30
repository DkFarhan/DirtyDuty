import { describe, expect, it } from "vitest"
import {
  clockIn,
  dayKeyIn,
  dueClockTime,
  formatClockTime,
  formatDateTime,
  formatHour,
  formatLongDate,
  formatMediumDate,
  formatMonthYear,
  formatRelativeDays,
  formatShortDate,
  formatTimeZoneName,
  formatWeekdayDate,
  formatWeekdayShort,
  hourIn,
  resolveTimeZone,
  todayIn,
} from "./datetime"

const TWELVE_HOUR = /^(1[0-2]|[1-9]):[0-5]\d (AM|PM)$/

describe("time zones", () => {
  // 02:30 UTC on Dec 6: 10:30 PM Dec 5 in Halifax, 8:30 AM Dec 6 in Dhaka.
  const instant = new Date("2026-12-06T02:30:00Z")

  it("puts the same instant on different calendar days", () => {
    expect(todayIn("America/Halifax", instant)).toBe("2026-12-05")
    expect(todayIn("Asia/Dhaka", instant)).toBe("2026-12-06")
    expect(formatClockTime(instant, "America/Halifax")).toBe("10:30 PM")
    expect(formatClockTime(instant, "Asia/Dhaka")).toBe("8:30 AM")
    expect(formatWeekdayShort(instant, "America/Halifax")).toBe("Sat")
    expect(formatWeekdayShort(instant, "Asia/Dhaka")).toBe("Sun")
  })

  it("accepts an ISO string as well as a Date", () => {
    expect(formatClockTime("2026-12-06T02:30:00Z", "Asia/Dhaka")).toBe("8:30 AM")
    expect(dayKeyIn(instant.getTime(), "America/Halifax")).toBe("2026-12-05")
  })

  it("follows the DST change in Halifax", () => {
    // Clocks fall back from 2:00 ADT to 1:00 AST on 2026-11-01.
    expect(formatClockTime("2026-11-01T04:30:00Z", "America/Halifax")).toBe("1:30 AM")
    expect(formatClockTime("2026-11-01T05:30:00Z", "America/Halifax")).toBe("1:30 AM")
    expect(formatClockTime("2026-11-01T22:00:00Z", "America/Halifax")).toBe("6:00 PM")
    expect(formatClockTime("2026-10-31T22:00:00Z", "America/Halifax")).toBe("7:00 PM")
    expect(todayIn("America/Halifax", new Date("2026-11-01T03:30:00Z"))).toBe("2026-11-01")
  })
})

describe("12-hour clock", () => {
  it("never shows seconds", () => {
    expect(formatClockTime("2026-12-06T18:05:42Z", "UTC")).toBe("6:05 PM")
  })

  it("writes midnight and noon as 12", () => {
    expect(formatClockTime("2026-12-06T00:00:00Z", "UTC")).toBe("12:00 AM")
    expect(formatClockTime("2026-12-06T12:00:00Z", "UTC")).toBe("12:00 PM")
    expect(formatHour("2026-12-06T00:00:00Z", "UTC")).toBe("12 AM")
  })

  it("keeps 24-hour keys for internal use", () => {
    expect(clockIn("UTC", "2026-12-06T00:05:00Z")).toBe("00:05")
    expect(clockIn("UTC", "2026-12-06T18:30:00Z")).toBe("18:30")
    expect(hourIn("2026-12-06T23:59:00Z", "UTC")).toBe(23)
  })
})

describe("formats", () => {
  const instant = "2026-12-06T18:00:00Z"

  it("uses en-US shapes", () => {
    expect(formatShortDate(instant, "UTC")).toBe("Dec 6")
    expect(formatWeekdayDate(instant, "UTC")).toBe("Sun, Dec 6")
    expect(formatMediumDate(instant, "UTC")).toBe("Dec 6, 2026")
    expect(formatLongDate(instant, "UTC")).toBe("December 6, 2026")
    expect(formatDateTime(instant, "UTC")).toBe("Dec 6, 2026, 6:00 PM")
    expect(formatMonthYear(instant, "UTC")).toBe("Dec 2026")
  })

  it("shows a bare calendar date as that day in every zone", () => {
    expect(formatWeekdayDate("2026-12-06", "Pacific/Kiritimati")).toBe("Sun, Dec 6")
    expect(formatWeekdayDate("2026-12-06", "Pacific/Pago_Pago")).toBe("Sun, Dec 6")
    expect(dayKeyIn("2026-12-06", "Asia/Dhaka")).toBe("2026-12-06")
  })

  it("says relative days in words", () => {
    expect(formatRelativeDays(0)).toBe("today")
    expect(formatRelativeDays(1)).toBe("tomorrow")
    expect(formatRelativeDays(-1)).toBe("yesterday")
    expect(formatRelativeDays(3)).toBe("in 3 days")
  })
})

describe("bad input", () => {
  it("falls back to the device zone for an invalid time zone without throwing", () => {
    expect(resolveTimeZone("Not/AZone")).toBeUndefined()
    expect(resolveTimeZone(null)).toBeUndefined()
    expect(resolveTimeZone("Asia/Dhaka")).toBe("Asia/Dhaka")
    expect(formatClockTime("2026-12-06T18:00:00Z", "Not/AZone")).toMatch(TWELVE_HOUR)
    expect(formatDateTime("2026-12-06T18:00:00Z", "Not/AZone")).toMatch(
      /^[A-Z][a-z]{2} \d{1,2}, \d{4}, \d{1,2}:[0-5]\d (AM|PM)$/,
    )
    expect(todayIn("Not/AZone", new Date("2026-12-06T18:00:00Z"))).toMatch(/^2026-12-0[5-7]$/)
  })

  it("returns an unparseable string as given", () => {
    expect(formatClockTime("not a date", "UTC")).toBe("not a date")
    expect(formatDateTime("someday", "UTC")).toBe("someday")
    expect(formatMediumDate(new Date(Number.NaN), "UTC")).toBe("")
  })

  it("returns an impossible calendar date as given", () => {
    expect(formatMediumDate("2026-13-01", "UTC")).toBe("2026-13-01")
    expect(formatMediumDate("2026-02-30", "UTC")).toBe("2026-02-30")
    expect(formatMediumDate("2026-02-28", "UTC")).toBe("Feb 28, 2026")
  })
})

describe("dueClockTime", () => {
  const zone = "America/Los_Angeles"

  it("words a set due time with minutes", () => {
    expect(dueClockTime("2026-12-16T04:00:00Z", zone)).toBe("8:00 PM")
    expect(dueClockTime("2026-12-16T15:30:00Z", zone, "CALENDAR")).toBe("7:30 AM")
  })

  it("shows no time for an all-day chore: no deadline, or an open copy's end-of-day fallback", () => {
    expect(dueClockTime(null, zone, "CALENDAR")).toBeNull()
    expect(dueClockTime("2026-12-17T07:59:00Z", zone, "AFTER_COMPLETION")).toBeNull()
  })

  it("shows a calendar chore's explicit 11:59 PM", () => {
    expect(dueClockTime("2026-12-17T07:59:00Z", zone, "CALENDAR")).toBe("11:59 PM")
    expect(dueClockTime("2026-12-17T07:59:00Z", zone)).toBe("11:59 PM")
  })

  it("shows a When needed deadline's time, unless it's only the end of its day", () => {
    expect(dueClockTime("2026-12-16T19:47:00Z", zone, "AS_NEEDED")).toBe("11:47 AM")
    expect(dueClockTime("2026-12-17T07:59:00Z", zone, "AS_NEEDED")).toBeNull()
  })
})

describe("formatTimeZoneName", () => {
  it("names a zone the way people say it", () => {
    expect(formatTimeZoneName("America/Los_Angeles")).toBe("Pacific Time (Los Angeles)")
    expect(formatTimeZoneName("Europe/London")).toMatch(/\(London\)$/)
  })

  it("falls back to the IANA id", () => {
    expect(formatTimeZoneName("Not/AZone")).toBe("Not/AZone")
    expect(formatTimeZoneName("")).toBe("")
  })
})
