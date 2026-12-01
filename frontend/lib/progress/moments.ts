import type { LevelMoment, ProgressMoment } from "./api"

/**
 * Queue order (after the chore's "+N" float, which always plays first): quest-done toasts, a
 * streak orb, then a medal, then the level or rank.
 */
const ORDER: Record<ProgressMoment["type"], number> = {
  QUEST_DONE: 0,
  ORB_UNLOCKED: 1,
  MEDAL_UNLOCKED: 2,
  LEVEL_UP: 3,
  RANK_UP: 3,
}

/**
 * The queue after a fetch: what was queued plus anything new, without keys already shown this
 * session (even if their ack failed) or already queued, in show order. A newer level moment replaces
 * a queued older one (only the latest level is celebrated).
 */
export function mergeMoments(
  queued: readonly ProgressMoment[],
  incoming: readonly ProgressMoment[],
  shown: ReadonlySet<string>,
): ProgressMoment[] {
  const byKey = new Map<string, ProgressMoment>()
  for (const moment of [...queued, ...incoming]) {
    if (shown.has(moment.key) || byKey.has(moment.key)) continue
    byKey.set(moment.key, moment)
  }
  let merged = [...byKey.values()]
  const levels = merged.filter(isLevelMoment)
  if (levels.length > 1) {
    const latest = levels.reduce((a, b) => (b.toLevel > a.toLevel ? b : a))
    merged = merged.filter((moment) => !isLevelMoment(moment) || moment === latest)
  }
  // A stable sort keeps arrival order within a type.
  return merged.sort((a, b) => ORDER[a.type] - ORDER[b.type])
}

export function isLevelMoment(moment: ProgressMoment): moment is LevelMoment {
  return moment.type === "LEVEL_UP" || moment.type === "RANK_UP"
}

/** Mirrors the backend's scoring: effort (the chore's difficulty) × 10 on time, × 5 late. */
export const ON_TIME_POINTS_PER_EFFORT = 10
export const LATE_POINTS_PER_EFFORT = 5

export type CompletionPoints = { points: number; late: boolean }

/**
 * The points a completion earns, from the occurrence's own data: on time when there is no due time
 * or it's done by then. Null when the difficulty is unknown, so the caller waits for the server.
 */
export function completionPoints(
  difficulty: number | null | undefined,
  dueAt: string | null | undefined,
  completedAt: Date | string = new Date(),
): CompletionPoints | null {
  if (typeof difficulty !== "number" || !Number.isFinite(difficulty) || difficulty <= 0) {
    return null
  }
  const done = typeof completedAt === "string" ? Date.parse(completedAt) : completedAt.getTime()
  const due = dueAt ? Date.parse(dueAt) : Number.NaN
  const late = Number.isFinite(due) && Number.isFinite(done) && done > due
  return {
    points: difficulty * (late ? LATE_POINTS_PER_EFFORT : ON_TIME_POINTS_PER_EFFORT),
    late,
  }
}

const SMALL_NUMBERS = [
  "zero",
  "one",
  "two",
  "three",
  "four",
  "five",
  "six",
  "seven",
  "eight",
  "nine",
]

function count(n: number, noun: string) {
  const word = n >= 0 && n < SMALL_NUMBERS.length ? SMALL_NUMBERS[n] : String(n)
  return `${word} ${noun}${n === 1 ? "" : "s"}`
}

/** "You're a Regular now, two levels away from Veteran." / "You're at the top rank." */
export function levelUpLine(moment: LevelMoment): string {
  if (!moment.nextRank) return "You're at the top rank."
  const away = Math.max(1, moment.nextRank.level - moment.toLevel)
  return `You're a ${moment.rank} now, ${count(away, "level")} away from ${moment.nextRank.name}.`
}

/** The rank-up line: a ring upgrade is mentioned only when the ring's tier changed. */
export function rankUpLine(moment: LevelMoment): string {
  return moment.ringTier !== moment.previousRingTier
    ? `Level ${moment.toLevel}. Your avatar ring got an upgrade, and everyone in the house will see it.`
    : `Level ${moment.toLevel}. Everyone in the house can see your new rank.`
}

/** Ranks in order (backend ProgressLevels.Rank), for "Rank {i} of 10" and the rank path. */
export const RANKS = [
  { name: "Rookie", level: 1 },
  { name: "Recruit", level: 5 },
  { name: "Regular", level: 10 },
  { name: "Veteran", level: 15 },
  { name: "Elite", level: 20 },
  { name: "Guardian", level: 25 },
  { name: "Champion", level: 30 },
  { name: "Master", level: 35 },
  { name: "Legend", level: 40 },
  { name: "Mythic", level: 45 },
] as const

/** 1-based position of a rank name (1 for an unknown one). */
export function rankIndex(rank: string): number {
  const index = RANKS.findIndex((item) => item.name === rank)
  return index < 0 ? 1 : index + 1
}
