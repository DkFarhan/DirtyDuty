import { Crown, HandHeart, Users } from "lucide-react"
import type { LevelMoment, OrbUnlockedMoment } from "@/lib/progress/api"
import type { MedalUnlockProps } from "./medal-unlock"

export const momentPreviews = [
  "none",
  "float",
  "float-late",
  "orb",
  "orb-eternal",
  "medal",
  "medal-award",
  "level",
  "rank-tier",
  "rank-same",
  "mythic",
] as const

export type MomentPreview = (typeof momentPreviews)[number]

export const momentPreviewLabel: Record<MomentPreview, string> = {
  none: "No moment",
  float: "Completion float (+30)",
  "float-late": "Completion float, late (+15 · late)",
  orb: "Orb unlock: Unbroken + shield",
  "orb-eternal": "Orb unlock: Eternal (no Next up)",
  medal: "Medal unlock: Backup Hero",
  "medal-award": "Medal unlock: MVP (one tier, won twice)",
  level: "Level-up: 12 → 13",
  "rank-tier": "Rank-up: Veteran (ring upgrade)",
  "rank-same": "Rank-up: Recruit (same ring)",
  mythic: "Level-up at Mythic",
}

export const ORB_PREVIEW: OrbUnlockedMoment = {
  type: "ORB_UNLOCKED",
  key: "orb:2026-11-16",
  orb: "unbroken",
  weeks: 8,
  shieldEarned: true,
  nextOrb: "ironclad",
  weeksToNextOrb: 4,
}

export const ORB_ETERNAL_PREVIEW: OrbUnlockedMoment = {
  type: "ORB_UNLOCKED",
  key: "orb:2027-11-15",
  orb: "eternal",
  weeks: 52,
  shieldEarned: false,
  nextOrb: null,
  weeksToNextOrb: null,
}

export const MEDAL_PREVIEW: Omit<MedalUnlockProps, "onClose" | "inertSelector"> = {
  name: "Backup Hero",
  reason: "You did 10 When-needed jobs for your housemates.",
  icon: Users,
  tier: 2,
  maxTier: 3,
  next: {
    name: "Savior",
    detail: "15 more takeovers",
    icon: HandHeart,
    current: 10,
    target: 25,
    previous: 9,
  },
}

/** A one-tier monthly award: the chip counts wins instead of "Tier 1 of 1". */
export const MEDAL_AWARD_PREVIEW: Omit<MedalUnlockProps, "onClose" | "inertSelector"> = {
  name: "MVP",
  reason: "You were the house MVP.",
  icon: Crown,
  tier: 1,
  maxTier: 1,
  count: 2,
  next: null,
}

export const LEVEL_PREVIEW: LevelMoment = {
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
}

export const RANK_TIER_PREVIEW: LevelMoment = {
  type: "RANK_UP",
  key: "level:15",
  fromLevel: 14,
  toLevel: 15,
  rank: "Veteran",
  previousRank: "Regular",
  nextRank: { name: "Elite", level: 20 },
  ringTier: 1,
  previousRingTier: 0,
  pointsThisWeek: 210,
  pointsToNext: 640,
}

export const RANK_SAME_PREVIEW: LevelMoment = {
  type: "RANK_UP",
  key: "level:5",
  fromLevel: 4,
  toLevel: 5,
  rank: "Recruit",
  previousRank: "Rookie",
  nextRank: { name: "Regular", level: 10 },
  ringTier: 0,
  previousRingTier: 0,
  pointsThisWeek: 95,
  pointsToNext: 260,
}

export const MYTHIC_PREVIEW: LevelMoment = {
  type: "LEVEL_UP",
  key: "level:47",
  fromLevel: 46,
  toLevel: 47,
  rank: "Mythic",
  previousRank: "Mythic",
  nextRank: null,
  ringTier: 3,
  previousRingTier: 3,
  pointsThisWeek: 320,
  pointsToNext: 2140,
}
