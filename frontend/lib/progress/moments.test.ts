import { describe, expect, it } from "vitest"
import type { LevelMoment, MedalUnlockedMoment, OrbUnlockedMoment, QuestDoneMoment } from "./api"
import { completionPoints, levelUpLine, mergeMoments, rankUpLine } from "./moments"

const orb: OrbUnlockedMoment = {
  type: "ORB_UNLOCKED",
  key: "orb:2026-11-16",
  orb: "unbroken",
  weeks: 8,
  shieldEarned: true,
  nextOrb: "ironclad",
  weeksToNextOrb: 4,
}

function level(over: Partial<LevelMoment> = {}): LevelMoment {
  return {
    type: "LEVEL_UP",
    key: "level:13",
    fromLevel: 12,
    toLevel: 13,
    rank: "Regular",
    previousRank: "Regular",
    nextRank: { name: "Veteran", level: 15 },
    ringTier: 0,
    previousRingTier: 0,
    pointsThisWeek: 140,
    pointsToNext: 580,
    ...over,
  }
}

describe("mergeMoments", () => {
  it("puts the orb before the level and skips keys already shown or queued", () => {
    const queued = mergeMoments([], [level(), orb], new Set())
    expect(queued.map((moment) => moment.key)).toEqual(["orb:2026-11-16", "level:13"])

    expect(mergeMoments(queued, [orb], new Set()).map((moment) => moment.key)).toEqual([
      "orb:2026-11-16",
      "level:13",
    ])
    expect(mergeMoments([], [level(), orb], new Set(["orb:2026-11-16"]))).toEqual([level()])
  })

  it("keeps only the latest level moment", () => {
    const later = level({ key: "level:14", toLevel: 14 })
    expect(mergeMoments([level()], [later], new Set())).toEqual([later])
  })
})

describe("completionPoints", () => {
  const due = "2026-11-25T18:00:00Z"

  it("is effort × 10 on time (or with no due time) and × 5 late", () => {
    expect(completionPoints(3, due, "2026-11-25T17:59:00Z")).toEqual({ points: 30, late: false })
    expect(completionPoints(3, due, "2026-11-25T18:00:00Z")).toEqual({ points: 30, late: false })
    expect(completionPoints(3, null, "2027-01-01T00:00:00Z")).toEqual({ points: 30, late: false })
    expect(completionPoints(3, due, "2026-11-25T18:01:00Z")).toEqual({ points: 15, late: true })
  })

  it("is null when the card doesn't know the effort", () => {
    expect(completionPoints(undefined, due)).toBeNull()
    expect(completionPoints(0, due)).toBeNull()
  })
})

describe("moment copy", () => {
  it("says how far the next rank is, or that this is the top", () => {
    expect(levelUpLine(level())).toBe("You're a Regular now, two levels away from Veteran.")
    expect(levelUpLine(level({ toLevel: 14 }))).toBe(
      "You're a Regular now, one level away from Veteran.",
    )
    expect(levelUpLine(level({ rank: "Mythic", nextRank: null }))).toBe("You're at the top rank.")
  })

  it("mentions the ring only when its tier changed", () => {
    const veteran = level({
      type: "RANK_UP",
      toLevel: 15,
      rank: "Veteran",
      previousRank: "Regular",
      ringTier: 1,
      previousRingTier: 0,
    })
    expect(rankUpLine(veteran)).toBe(
      "Level 15. Your avatar ring got an upgrade, and everyone in the house will see it.",
    )
    expect(rankUpLine({ ...veteran, rank: "Recruit", toLevel: 5, ringTier: 0 })).toBe(
      "Level 5. Everyone in the house can see your new rank.",
    )
  })
})

describe("quest toasts in the queue", () => {
  const quest: QuestDoneMoment = {
    type: "QUEST_DONE",
    key: "quest:q1",
    questId: "q1",
    questType: "ROOM_DUTY",
    title: "Bathroom duty",
    reward: 20,
    icon: "bathroom",
  }
  const medal: MedalUnlockedMoment = {
    type: "MEDAL_UNLOCKED",
    key: "medal:quests:1",
    medal: "quests",
    name: "Go-Getter",
    reason: "You finished 5 quests.",
    tier: 1,
    maxTier: 3,
    next: null,
  }

  it("plays quest toasts before medal unlocks and the level", () => {
    const queued = mergeMoments([], [level(), medal, orb, quest], new Set())
    expect(queued.map((moment) => moment.type)).toEqual([
      "QUEST_DONE",
      "ORB_UNLOCKED",
      "MEDAL_UNLOCKED",
      "LEVEL_UP",
    ])
  })
})
