import { api } from "@/lib/auth/api"
import type { StreakOrbName } from "./orbs"

/** House orb stages by house streak (backend HouseStages; lowercase ids). */
export type HouseStage =
  "seed" | "spark" | "glow" | "bloom" | "radiant" | "aurora" | "celestial" | "supernova"

export type WeekOutcome = "CLEAN" | "SHIELD_USED" | "MISSED" | "FROZEN"

/** GET /api/households/{id}/progress/me (backend ProgressMeResponse). */
export type ProgressMe = {
  /** Summed over every household: the level belongs to the user. */
  totalPoints: number
  level: number
  rank: string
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

function progressPath(householdId: string, resource: "me" | "household") {
  return `/api/households/${encodeURIComponent(householdId)}/progress/${resource}`
}

export const progressApi = {
  me: (householdId: string) => api.get<ProgressMe>(progressPath(householdId, "me")),
  household: (householdId: string) =>
    api.get<ProgressHousehold>(progressPath(householdId, "household")),
}
