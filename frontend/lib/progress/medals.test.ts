import { Award, Users } from "lucide-react"
import { describe, expect, it } from "vitest"
import type { ProgressTrophyCase } from "./api"
import {
  awardChipLabel,
  housemateStats,
  medalIcon,
  medalRow,
  nextTierLine,
  shelves,
  tierDots,
  titleTone,
  trophyPreview,
} from "./medals"

const medal = (key: string, tier = 1) => ({
  key,
  family: key,
  tier,
  maxTier: 3,
  name: key,
  earnedAt: "2026-11-01T00:00:00Z",
  count: 1,
  unit: "x",
})

const trophy: ProgressTrophyCase = {
  earnedCount: 5,
  toUnlockCount: 1,
  centrepiece: medal("flawless", 2),
  earned: ["takeovers", "flawless", "early_bird", "clutch_saves", "comeback_kid"].map((key) =>
    medal(key),
  ),
  closestToNext: [],
  stillToEarn: [{ key: "thanks", family: "Thanks", name: "Grateful", howToEarn: "", target: 10 }],
}

describe("medals", () => {
  it("maps families to icons and falls back for unknown keys", () => {
    expect(medalIcon("takeovers")).toBe(Users)
    expect(medalIcon("from_a_later_phase")).toBe(Award)
  })

  it("makes award titles gold and every other title mint", () => {
    expect(titleTone("AWARD")).toBe("gold")
    expect(titleTone("SPECIALITY")).toBe("mint")
    expect(titleTone("RANK")).toBe("mint")
  })

  it("lights a dot per earned tier", () => {
    expect(tierDots(2, 3)).toEqual([true, true, false])
  })

  it("leaves the centrepiece off the shelves, three to a shelf", () => {
    const rows = shelves(trophy)
    expect(rows.map((row) => row.map((item) => item.key))).toEqual([
      ["takeovers", "early_bird", "clutch_saves"],
      ["comeback_kid"],
    ])
  })

  it("names the tier a next medal follows, or the first medal of a family", () => {
    const base = {
      key: "k",
      family: "Takeovers",
      tier: 0,
      maxTier: 3,
      name: "Sidekick",
      current: 0,
      target: 1,
    }
    expect(nextTierLine({ ...base, previousName: null })).toBe("Your first Takeovers medal")
    expect(nextTierLine({ ...base, previousName: "Sidekick" })).toBe("Next tier after Sidekick")
  })

  it("previews the three newest medals and the next one to earn", () => {
    const preview = trophyPreview(trophy)
    expect(preview.earned.map((item) => item.key)).toEqual([
      "comeback_kid",
      "clutch_saves",
      "early_bird",
    ])
    expect(preview.next).toEqual({ key: "thanks", name: "Grateful" })
  })

  it("builds the housemate stats", () => {
    expect(
      housemateStats({
        streak: 6,
        streakOrb: "steadfast",
        weekDone: 4,
        weekCounted: 5,
        weekPoints: 200,
        onTimeRate: 0.94,
      }),
    ).toEqual([
      { value: "6 weeks", label: "Streak", sub: "Steadfast" },
      { value: "4 of 5", label: "This week", sub: "1 to go" },
      { value: "94%", label: "On time", sub: "This month" },
    ])
    const fresh = housemateStats({
      streak: 0,
      streakOrb: null,
      weekDone: 0,
      weekCounted: 0,
      weekPoints: 0,
      onTimeRate: null,
    })
    expect(fresh[1].sub).toBe("Nothing due")
    expect(fresh[2]).toEqual({ value: "–", label: "On time", sub: "No chores yet" })
  })

  it("shows five medals then +N, but never +1", () => {
    expect(medalRow([1, 2, 3, 4, 5, 6, 7, 8, 9])).toEqual({ shown: [1, 2, 3, 4, 5], more: 4 })
    expect(medalRow([1, 2, 3, 4, 5, 6])).toEqual({ shown: [1, 2, 3, 4, 5, 6], more: 0 })
    expect(awardChipLabel({ name: "MVP", count: 2 })).toBe("MVP ×2")
  })
})
