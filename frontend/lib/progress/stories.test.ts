import { describe, expect, it } from "vitest"
import { createProgressPreviewFixture } from "@/components/progress/progress-preview-fixtures"
import {
  recapPreview,
  welcomePreview,
} from "@/components/progress/stories/stories-preview-fixtures"
import type { ProgressMe } from "./api"
import { recapQuestsCopy } from "./quests"
import {
  lateChoresLine,
  rankingCopy,
  recapCards,
  riskBanner,
  riskCopy,
  welcomeStartCopy,
  yourWeekCopy,
} from "./stories"

const SATURDAY = Date.parse("2026-11-28T00:00:00Z")
const FRIDAY_NIGHT = SATURDAY - 60_000
const MONDAY_NOON = Date.parse("2026-11-30T12:00:00Z")

function me(over: Partial<ProgressMe["streak"]> = {}, risk: Partial<ProgressMe["risk"]> = {}) {
  const base = createProgressPreviewFixture("five").me!
  return {
    ...base,
    streak: { ...base.streak, current: 7, shields: 0, ...over },
    risk: {
      weekStart: "2026-11-23",
      opensAt: "2026-11-28T00:00:00Z",
      closesAt: "2026-11-30T12:00:00Z",
      counted: 6,
      done: 4,
      dismissedWeek: null,
      ...risk,
    },
  } satisfies ProgressMe
}

describe("riskBanner", () => {
  it("shows from Saturday until the close with the streak and what's left", () => {
    const banner = riskBanner(me(), SATURDAY + 1000)
    expect(banner).toEqual({ show: true, streak: 7, left: 2 })
    expect(riskCopy(banner as Extract<typeof banner, { show: true }>)).toEqual({
      title: "Your 7-week streak is at risk",
      line: "2 chores left. Closes Mon at noon.",
    })
    expect(riskBanner(me(), MONDAY_NOON - 1).show).toBe(true)
  })

  it("hides before Saturday, after the close, with a shield, without a streak, when done or dismissed", () => {
    expect(riskBanner(me(), FRIDAY_NIGHT).show).toBe(false)
    expect(riskBanner(me(), MONDAY_NOON).show).toBe(false)
    expect(riskBanner(me({ shields: 1 }), SATURDAY).show).toBe(false)
    expect(riskBanner(me({ current: 0 }), SATURDAY).show).toBe(false)
    expect(riskBanner(me({}, { done: 6 }), SATURDAY).show).toBe(false)
    expect(riskBanner(me({}, { dismissedWeek: "2026-11-23" }), SATURDAY).show).toBe(false)
    // A dismissal from an earlier week doesn't hide this one.
    expect(riskBanner(me({}, { dismissedWeek: "2026-11-16" }), SATURDAY).show).toBe(true)
  })
})

describe("recap copy", () => {
  it("says why there are points for chores it doesn't count", () => {
    const week = recapPreview("BROKEN").yourWeek
    expect(lateChoresLine(week)).toBeNull()
    expect(lateChoresLine({ ...week, late: { chores: 1, points: 10 } })).toBe(
      "10 of your points are for a chore from an earlier week, done after that week closed.",
    )
    expect(lateChoresLine({ ...week, late: { chores: 2, points: 25 } })).toBe(
      "25 of your points are for 2 chores from earlier weeks, done after those weeks closed.",
    )
  })

  it("says Done for one quest and All 5 done for more", () => {
    const quests = { points: 20, newQuests: 1 } as Parameters<typeof recapQuestsCopy>[0]
    expect(recapQuestsCopy({ ...quests, done: 1, total: 1 }).headline).toBe("Done")
    expect(recapQuestsCopy({ ...quests, done: 5, total: 5 }).headline).toBe("All 5 done")
    expect(recapQuestsCopy({ ...quests, done: 0, total: 1 }).headline).toBe("0 of 1 done")
  })

  it("says what each outcome means for the streak", () => {
    expect(yourWeekCopy(recapPreview("CLEAN").yourWeek).line).toBe(
      "Everything done before the close. Your streak is now 7 weeks.",
    )
    expect(yourWeekCopy(recapPreview("SHIELD_USED").yourWeek)).toEqual({
      title: "Saved by a shield.",
      line: "1 left unfinished, so a shield kept your 7-week streak.",
    })
    expect(yourWeekCopy(recapPreview("BROKEN").yourWeek)).toEqual({
      title: "The streak reset.",
      line: "2 left unfinished at the close. Three clean weeks rebuild it.",
    })
    expect(yourWeekCopy(recapPreview("FROZEN").yourWeek)).toEqual({
      title: "A week off.",
      line: "Nothing was yours this week, so your streak stays at 7.",
    })
  })

  it("drops the house and ranking cards in a solo home, and names the chores to close the gap", () => {
    expect(recapCards(recapPreview("CLEAN"))).toEqual(["week", "house", "ranking", "records"])
    expect(recapCards(recapPreview("CLEAN", true))).toEqual(["week", "records"])
    expect(rankingCopy(recapPreview("CLEAN").ranking!).line).toBe(
      "80 points behind Sam. Two on-time chores would have closed it.",
    )
  })
})

describe("welcomeStartCopy (F50)", () => {
  it("doesn't call a first medal close before anything is done", () => {
    const start = welcomePreview(false).start!
    const fresh = { ...start, totalChores: 0, medalsUnlocked: 0, rarest: null }
    expect(welcomeStartCopy(fresh).medals.detail).toBe("Finish chores to earn your first")
    expect(welcomeStartCopy({ ...fresh, totalChores: 3 }).medals.detail).toBe(
      "Your first one is close",
    )
  })
})
