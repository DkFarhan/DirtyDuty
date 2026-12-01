import { describe, expect, it } from "vitest"
import type { ProgressHousehold, ProgressMe } from "./api"
import {
  heroCopy,
  historyCells,
  houseCard,
  levelCard,
  orbRow,
  rankingLayout,
  ringProgress,
} from "./view-model"

const streak = (over: Partial<ProgressMe["streak"]> = {}): ProgressMe["streak"] => ({
  current: 0,
  best: 0,
  shields: 0,
  shieldProgress: 0,
  currentOrb: null,
  nextOrb: "spark",
  weeksToNextOrb: 1,
  brokenWeek: null,
  ...over,
})

const household = (
  over: Partial<ProgressHousehold["house"]> = {},
  week: Partial<ProgressHousehold["thisWeek"]> = {},
  members = 3,
): ProgressHousehold => ({
  house: {
    streak: 9,
    best: 9,
    shields: 1,
    perfectWeeks: 0,
    stage: "radiant",
    bestStage: "radiant",
    memberCount: members,
    ...over,
  },
  thisWeek: {
    weekStart: "2026-11-23",
    closesAt: "2026-11-30T12:00:00Z",
    due: 10,
    done: 6,
    rate: 0.6,
    goal: 0.9,
    ...week,
  },
  ranking: Array.from({ length: members }, (_, i) => ({
    userId: `user-${i + 1}`,
    displayName: `Member ${i + 1}`,
    points: 100 - i * 10,
    onTimeRate: i === 0 ? 1 : null,
    rank: i + 1,
  })),
  lastWeek: null,
})

describe("orbRow", () => {
  it("before week 1 shows Spark, unlit, and everything locked", () => {
    const row = orbRow(0)
    expect(row.empty).toBe(true)
    expect(row.currentIndex).toBe(0)
    expect(row.cells).toHaveLength(10)
    expect(row.cells.every((cell) => cell.state === "locked")).toBe(true)
  })

  it("at 6 weeks: Spark and Kindle earned, Steadfast current, the rest locked", () => {
    const row = orbRow(6)
    expect(row.empty).toBe(false)
    expect(row.cells.map((cell) => cell.state)).toEqual([
      "earned",
      "earned",
      "current",
      ...Array(7).fill("locked"),
    ])
    expect(row.cells[1].caption).toBe("Kindle · 2 weeks")
  })

  it("at 52 weeks Eternal is current and every other orb is earned", () => {
    const row = orbRow(52)
    expect(row.currentIndex).toBe(9)
    expect(row.cells.slice(0, 9).every((cell) => cell.state === "earned")).toBe(true)
  })
})

describe("heroCopy", () => {
  it("has a first-orb invitation and the shield countdown before any streak", () => {
    expect(heroCopy(streak())).toEqual({
      eyebrow: null,
      title: "No streak yet",
      next: "Finish this week clean to light your first orb.",
      shields: { count: 0, label: "First shield at 4 weeks" },
      best: null,
    })
  })

  it("names the orb, the streak, what's next, shields and the best streak", () => {
    const copy = heroCopy(
      streak({
        current: 6,
        best: 9,
        shields: 2,
        currentOrb: "steadfast",
        nextOrb: "unbroken",
        weeksToNextOrb: 2,
      }),
    )
    expect(copy.eyebrow).toBe("STEADFAST")
    expect(copy.title).toBe("6-week streak")
    expect(copy.next).toBe("2 more clean weeks unlock Unbroken.")
    expect(copy.shields.label).toBe("2 shields ready")
    expect(copy.best).toBe("Best: 9 weeks")
  })

  it("has no next line once Eternal is held", () => {
    const copy = heroCopy(
      streak({ current: 60, best: 60, currentOrb: "eternal", nextOrb: null, weeksToNextOrb: null }),
    )
    expect(copy.next).toBeNull()
    expect(heroCopy(streak({ shieldProgress: 3 })).shields.label).toBe(
      "Next shield in 1 clean week",
    )
  })
})

describe("levelCard", () => {
  const me = (over: Partial<ProgressMe>): ProgressMe =>
    ({
      totalPoints: 3520,
      level: 12,
      rank: "Regular",
      pointsIntoLevel: 220,
      pointsForNextLevel: 540,
      nextRank: { name: "Veteran", level: 15 },
      ...over,
    }) as ProgressMe

  it("fills the bar and counts what's left to the next level", () => {
    const card = levelCard(me({}))
    expect(card.points).toBe("3,520 points earned")
    expect(card.toNext).toBe("320 to Level 13")
    expect(card.nextRank).toBe("Veteran at 15")
    expect(card.fraction).toBeCloseTo(220 / 540)
  })

  it("shows Max level, a full bar and no next rank at the cap", () => {
    const card = levelCard(
      me({ level: 50, rank: "Mythic", pointsForNextLevel: null, nextRank: null }),
    )
    expect(card.atCap).toBe(true)
    expect(card.toNext).toBe("Max level")
    expect(card.fraction).toBe(1)
    expect(card.nextRank).toBeNull()
  })
})

describe("houseCard helper text", () => {
  it("counts the chores still needed for 90%", () => {
    // ceil(0.9 × 10) − 6 = 3
    expect(houseCard(household()).helper).toBe("3 more chores keep the streak alive")
    expect(houseCard(household({}, { done: 8, rate: 0.8 })).helper).toBe(
      "1 more chore keeps the streak alive",
    )
    expect(houseCard(household()).status).toBe("Behind this week")
  })

  it("says when the goal is reached or nothing is due, and follows you in a solo house", () => {
    const reached = houseCard(household({}, { done: 9, rate: 0.9 }))
    expect(reached.helper).toBe("Goal reached. Keep it going.")
    expect(reached.onTrack).toBe(true)
    expect(houseCard(household({}, { due: 0, done: 0, rate: null })).helper).toBe(
      "Nothing due yet this week.",
    )
    const solo = houseCard(household({ memberCount: 1 }, {}, 1))
    expect(solo.solo).toBe(true)
    expect(solo.title).toMatch(/, just you$/)
    expect(solo.helper).toBe("In a solo home, the orb follows your own streak.")
  })

  it("is on track in a solo home only when every counted chore is done", () => {
    // 9 of 10 meets the house goal, but the member's clean week needs all 10.
    const nine = houseCard(household({ memberCount: 1 }, { done: 9, rate: 0.9 }, 1))
    expect(nine.onTrack).toBe(false)
    expect(nine.status).toBe("Behind this week")
    const all = houseCard(household({ memberCount: 1 }, { done: 10, rate: 1 }, 1))
    expect(all.onTrack).toBe(true)
  })
})

describe("rankingLayout", () => {
  const color = () => "teal"

  it("uses a podium for 4 or more members, then rows", () => {
    const layout = rankingLayout(household({}, {}, 5), "user-2", color)
    expect(layout.kind).toBe("podium")
    if (layout.kind !== "podium") return
    expect(layout.podium.map((member) => member.rank)).toEqual([1, 2, 3])
    expect(layout.rows.map((member) => member.rank)).toEqual([4, 5])
    expect(layout.podium[1].isYou).toBe(true)
    expect(layout.podium[0].onTime).toBe("100% on time")
  })

  it("uses rows only under 4 members and hides for a solo household", () => {
    expect(rankingLayout(household({}, {}, 3), null, color).kind).toBe("rows")
    expect(rankingLayout(household({ memberCount: 1 }, {}, 1), null, color).kind).toBe("hidden")
  })
})

describe("historyCells", () => {
  it("lays the last 11 weeks by date and ends with this week", () => {
    const cells = historyCells(
      [
        { weekStart: "2026-09-07", outcome: "CLEAN" },
        { weekStart: "2026-11-02", outcome: "SHIELD_USED" },
        { weekStart: "2026-11-09", outcome: "FROZEN" },
        { weekStart: "2026-11-16", outcome: "MISSED" },
      ],
      { weekStart: "2026-11-23", done: 2, counted: 5 },
    )
    expect(cells).toHaveLength(12)
    expect(cells[0].weekStart).toBe("2026-09-07")
    expect(cells.map((cell) => cell.kind)).toEqual([
      "clean",
      ...Array(7).fill("empty"),
      "shield",
      "off",
      "missed",
      "now",
    ])
  })

  it("calls a frozen week a week off, matching the Monday recap", () => {
    const [cell] = historyCells([{ weekStart: "2026-11-16", outcome: "FROZEN" }], {
      weekStart: "2026-11-23",
      done: 0,
      counted: 0,
    }).slice(-2)
    expect(cell).toMatchObject({
      kind: "off",
      label: "Week off",
      spoken: "Week off: nothing was yours this week",
    })
  })

  it("fills this week by done over counted, empty with nothing counted", () => {
    const now = (done: number, counted: number) =>
      historyCells([], { weekStart: "2026-11-23", done, counted })[11]
    expect(now(2, 5)).toMatchObject({ kind: "now", fill: 0.4, spoken: "This week: 2 of 5 done" })
    expect(now(0, 0)).toMatchObject({ fill: 0, spoken: "This week" })
    expect(now(7, 5).fill).toBe(1)
  })

  it("is all empty plus this week for a brand-new member", () => {
    const cells = historyCells([], { weekStart: "2026-11-23", done: 0, counted: 0 })
    expect(cells.slice(0, 11).every((cell) => cell.kind === "empty")).toBe(true)
    expect(cells[11]).toMatchObject({ kind: "now", weekStart: "2026-11-23" })
  })
})

describe("ringProgress", () => {
  it("is done over counted, and 0 with nothing counted", () => {
    expect(ringProgress(6, 4)).toBeCloseTo(4 / 6)
    expect(ringProgress(0, 0)).toBe(0)
    expect(ringProgress(3, 5)).toBe(1)
  })
})
