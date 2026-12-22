import { describe, expect, it } from "vitest"
import { choiceFor, customFor, presetRule, repeatsLabel, seriesLabel } from "./repeat"

describe("repeating Board events (C1)", () => {
  it("builds each preset from the event's date", () => {
    // Thursday, November 26 2026.
    expect(presetRule("NONE", "2026-11-26")).toBeNull()
    expect(presetRule("WEEKLY", "2026-11-26")).toBe("FREQ=WEEKLY;BYDAY=TH")
    expect(presetRule("BIWEEKLY", "2026-11-26")).toBe("FREQ=WEEKLY;INTERVAL=2;BYDAY=TH")
    expect(presetRule("MONTHLY", "2026-11-26")).toBe("FREQ=MONTHLY;BYMONTHDAY=26")
    expect(presetRule("YEARLY", "2026-11-26")).toBe("FREQ=YEARLY;BYMONTH=11;BYMONTHDAY=26")
    // The 31st stays the 31st; the server clamps it in shorter months.
    expect(presetRule("MONTHLY", "2026-01-31")).toBe("FREQ=MONTHLY;BYMONTHDAY=31")
  })

  it("shows a saved rule as its preset, or as Custom", () => {
    expect(choiceFor(null, "", "2026-11-26")).toBe("NONE")
    expect(choiceFor("FREQ=WEEKLY;BYDAY=TH", "", "2026-11-26")).toBe("WEEKLY")
    expect(choiceFor("FREQ=MONTHLY;BYMONTHDAY=26", "", "2026-11-26")).toBe("MONTHLY")
    expect(choiceFor("FREQ=WEEKLY;BYDAY=TH", "2027-03-01", "2026-11-26")).toBe("CUSTOM")
    expect(choiceFor("FREQ=DAILY;INTERVAL=3", "", "2026-11-26")).toBe("CUSTOM")
  })

  it("starts Custom from the saved rule, without seasons", () => {
    const custom = customFor("FREQ=DAILY;INTERVAL=3;COUNT=6", "", "2026-11-26")
    expect(custom.recurrence).toMatchObject({ frequency: "DAILY", interval: 3, activeMonths: [] })
    expect(custom).toMatchObject({ seasonal: false, endMode: "COUNT", count: 6 })
    expect(customFor(null, "", "2026-11-26").recurrence.frequency).toBe("WEEKLY")
  })

  it("words a repeat the same way for the form, the card and the details", () => {
    const on = { startsOn: "2026-11-26" }
    expect(repeatsLabel(null)).toBeNull()
    expect(repeatsLabel("FREQ=WEEKLY;BYDAY=TH", on)).toBe("Repeats every week")
    expect(repeatsLabel("FREQ=WEEKLY;INTERVAL=2;BYDAY=TH", on)).toBe("Repeats every 2 weeks")
    expect(repeatsLabel("FREQ=MONTHLY;BYMONTHDAY=1", on)).toBe("Repeats every month on the 1st")
    expect(repeatsLabel("FREQ=YEARLY;BYMONTH=11;BYMONTHDAY=26", on)).toBe("Repeats every year")
    expect(repeatsLabel("FREQ=DAILY;INTERVAL=3;COUNT=6", on)).toBe("Repeats every 3 days · 6 times")
    expect(repeatsLabel("FREQ=WEEKLY;BYDAY=MO,WE", { ...on, endsOn: "2027-03-01" })).toBe(
      "Repeats weekly on Mon and Wed · until Mar 1",
    )
    expect(
      seriesLabel({
        rule: "FREQ=WEEKLY;BYDAY=TH;COUNT=8",
        startsOn: "2026-11-26",
        endsOn: null,
        remainingCount: 6,
      }),
    ).toBe("Repeats every week · 6 more times")
    expect(
      seriesLabel({
        rule: "FREQ=WEEKLY;BYDAY=TH;COUNT=8",
        startsOn: "2026-11-26",
        endsOn: null,
        remainingCount: 0,
      }),
    ).toBe("Repeats every week · last time")
  })
})
