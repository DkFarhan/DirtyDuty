import { api } from "@/lib/auth/api"
import type { StreakOrbName } from "./orbs"

/** House orb stages by house streak (backend HouseStages; lowercase ids). */
export type HouseStage =
  "seed" | "spark" | "glow" | "bloom" | "radiant" | "aurora" | "celestial" | "supernova"

export type WeekOutcome = "CLEAN" | "SHIELD_USED" | "MISSED" | "FROZEN"

/** The rank rim on the avatar ring (backend ProgressLevels.ringTier). */
export type RankTier = 0 | 1 | 2 | 3

/** GET /api/households/{id}/progress/me (backend ProgressMeResponse). */
export type ProgressMe = {
  /** Summed over every household: the level belongs to the user. */
  totalPoints: number
  level: number
  rank: string
  /** The avatar ring's rank rim: 0 Rookie–Regular, 1 Veteran–Elite, 2 Guardian–Champion, 3 Master–Mythic. */
  rankTier: RankTier
  pointsIntoLevel: number
  /** The size of the current level; null at the cap (50). */
  pointsForNextLevel: number | null
  /** Null at the top rank (Mythic). */
  nextRank: { name: string; level: number } | null
  thisWeek: {
    weekStart: string
    points: number
    onTimeCount: number
    lateCount: number
    /** The viewer's counted chores this week, by the weekly close's rules. */
    counted: number
    done: number
  }
  streak: {
    current: number
    best: number
    shields: number
    /** Clean weeks towards the next shield (0–3). */
    shieldProgress: number
    currentOrb: StreakOrbName | null
    nextOrb: StreakOrbName | null
    weeksToNextOrb: number | null
    brokenWeek: string | null
  }
  /** The last 12 closed weeks, oldest first; weeks with no result are absent. */
  history: { weekStart: string; outcome: WeekOutcome }[]
  records: {
    bestWeekChores: number
    longestStreak: number
    totalChores: number
    /** 0–1, null before any chore. */
    onTimeRate: number | null
  }
}

/** GET /api/households/{id}/progress/household (backend ProgressHouseholdResponse). */
export type ProgressHousehold = {
  house: {
    streak: number
    best: number
    shields: number
    perfectWeeks: number
    stage: HouseStage
    bestStage: HouseStage
    memberCount: number
  }
  thisWeek: {
    weekStart: string
    closesAt: string
    due: number
    done: number
    /** done / due; null while nothing is due. */
    rate: number | null
    goal: number
  }
  ranking: {
    userId: string
    displayName: string
    points: number
    onTimeRate: number | null
    rank: number
  }[]
  lastWeek: {
    weekStart: string
    outcome: "MET" | "SHIELD_USED" | "MISSED" | "FROZEN"
    rate: number | null
    shieldUsed: boolean
    you: { outcome: WeekOutcome; points: number; rank: number } | null
  } | null
}

/** A new streak orb from a closed CLEAN week on the ladder (backend OrbUnlocked). */
export type OrbUnlockedMoment = {
  type: "ORB_UNLOCKED"
  /** "orb:{weekStart}" */
  key: string
  orb: StreakOrbName
  weeks: number
  shieldEarned: boolean
  /** Null once Eternal is held. */
  nextOrb: StreakOrbName | null
  weeksToNextOrb: number | null
}

/** A level reached since the last one seen (backend LevelUp). RANK_UP when the rank changed. */
export type LevelMoment = {
  type: "LEVEL_UP" | "RANK_UP"
  /** "level:{toLevel}" */
  key: string
  fromLevel: number
  toLevel: number
  rank: string
  previousRank: string
  /** Null at the top rank (Mythic). */
  nextRank: { name: string; level: number } | null
  ringTier: RankTier
  previousRingTier: RankTier
  pointsThisWeek: number
  /** Null at level 50. */
  pointsToNext: number | null
}

/**
 * A new medal. Reserved for Phase 5: the backend doesn't produce it yet, but the queue and the
 * unlock screen already handle it.
 */
export type MedalUnlockedMoment = {
  type: "MEDAL_UNLOCKED"
  key: string
  medal: string
  name: string
  /** "You took over 10 chores for your housemates." */
  reason: string
  tier: number
  maxTier: number
  /** Null at the top tier. */
  next: { name: string; remaining: string; current: number; target: number } | null
}

export type ProgressMoment = OrbUnlockedMoment | MedalUnlockedMoment | LevelMoment

/** GET /api/households/{id}/progress/moments */
export type ProgressMoments = { moments: ProgressMoment[] }

function progressPath(householdId: string, resource: "me" | "household" | "moments") {
  return `/api/households/${encodeURIComponent(householdId)}/progress/${resource}`
}

export const progressApi = {
  me: (householdId: string) => api.get<ProgressMe>(progressPath(householdId, "me")),
  household: (householdId: string) =>
    api.get<ProgressHousehold>(progressPath(householdId, "household")),
  moments: (householdId: string) => api.get<ProgressMoments>(progressPath(householdId, "moments")),
  /** Marks moments as seen (204). */
  ackMoments: (householdId: string, keys: string[]) =>
    api.post<void>(`${progressPath(householdId, "moments")}/ack`, { keys }),
}
