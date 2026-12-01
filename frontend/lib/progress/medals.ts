/**
 * Medals and titles for the trophy case, the housemate card and the medal unlock: icons by family
 * key (backend BadgeCatalog) and pure copy/layout builders. No React state, no fetching.
 */
import {
  Award,
  Crown,
  Flag,
  HandHeart,
  Heart,
  HeartHandshake,
  Hourglass,
  type LucideIcon,
  Shield,
  Sunrise,
  Target,
  TrendingUp,
  Users,
  Zap,
} from "lucide-react"
import type { EarnedMedal, ProgressHousemate, ProgressTrophyCase, TitleKind } from "./api"
import { ORB_PALETTES } from "./orbs"

/** One icon per medal family; every tier of a family shares it. */
export const MEDAL_ICONS: Record<string, LucideIcon> = {
  takeovers: Users,
  clutch_saves: Hourglass,
  early_bird: Sunrise,
  flawless: Shield,
  comeback_kid: TrendingUp,
  thanks_received: Heart,
  thanks_given: HandHeart,
  first_responder: Zap,
  mvp: Crown,
  most_reliable: Target,
  best_teammate: HeartHandshake,
  quests: Flag,
}

/** The family's icon; a generic award for a key this build doesn't know yet. */
export function medalIcon(key: string): LucideIcon {
  return MEDAL_ICONS[key] ?? Award
}

/** Award titles are gold (earned); speciality and rank titles are mint. */
export function titleTone(kind: TitleKind | null | undefined): "gold" | "mint" {
  return kind === "AWARD" ? "gold" : "mint"
}

/**
 * A medal's tier wording. One-tier families (MVP, Most Reliable, Best Teammate) have no ladder, so
 * "Tier 1 of 1" says nothing: they show how often they were won instead ("Won 2 times").
 */
export function medalTierLabel({
  tier,
  maxTier,
  count,
}: {
  tier: number
  maxTier: number
  /** Events counted (wins, for a one-tier award); missing on an older payload. */
  count?: number
}): string {
  if (maxTier > 1) return `Tier ${tier} of ${maxTier}`
  if (tier === 0) return "Not won yet"
  const wins = Math.max(1, count ?? 1)
  return `Won ${wins} ${wins === 1 ? "time" : "times"}`
}

/** Lit dots for the tiers earned: [true, false, false] for tier 1 of 3. */
export function tierDots(tier: number, maxTier: number): boolean[] {
  return Array.from({ length: Math.max(1, maxTier) }, (_, index) => index < tier)
}

/** "7 perfect weeks so far." under the centrepiece. */
export function centrepieceLine(medal: EarnedMedal): string {
  return `Your rarest medal. ${medal.count} ${medal.unit} so far.`
}

/** The cabinet's shelves: earned medals other than the centrepiece, three to a shelf. */
export function shelves(trophy: ProgressTrophyCase, perShelf = 3): EarnedMedal[][] {
  const onShelf = trophy.earned.filter((medal) => medal.key !== trophy.centrepiece?.key)
  const rows: EarnedMedal[][] = []
  for (let i = 0; i < onShelf.length; i += perShelf) rows.push(onShelf.slice(i, i + perShelf))
  return rows
}

/** "Next tier after Appreciated" / "Your first Takeovers medal". */
export function nextTierLine(item: ProgressTrophyCase["closestToNext"][number]): string {
  return item.previousName
    ? `Next tier after ${item.previousName}`
    : `Your first ${item.family} medal`
}

/** The Progress tab's trophy row: up to three earned medals, then the closest locked one. */
export function trophyPreview(trophy: ProgressTrophyCase) {
  const earned = [...trophy.earned].reverse().slice(0, 3)
  const next = trophy.closestToNext.find((item) => item.tier === 0) ?? trophy.stillToEarn[0]
  return {
    earned,
    next: next ? { key: next.key, name: next.name } : null,
    countLabel: `${trophy.earnedCount} EARNED`,
  }
}

// ---- Housemate card ------------------------------------------------------------------------

export type HousemateStat = { value: string; label: string; sub: string }

/** Streak, this week, on time: the card's three stats. */
export function housemateStats(stats: ProgressHousemate["stats"]): HousemateStat[] {
  const orb = stats.streakOrb ? ORB_PALETTES[stats.streakOrb].label : "Not lit yet"
  const left = Math.max(0, stats.weekCounted - stats.weekDone)
  const weekSub =
    stats.weekCounted === 0 ? "Nothing due" : left === 0 ? "All done" : `${left} to go`
  return [
    {
      value: `${stats.streak} ${stats.streak === 1 ? "week" : "weeks"}`,
      label: "Streak",
      sub: orb,
    },
    { value: `${stats.weekDone} of ${stats.weekCounted}`, label: "This week", sub: weekSub },
    {
      value: stats.onTimeRate === null ? "–" : `${Math.round(stats.onTimeRate * 100)}%`,
      label: "On time",
      sub: stats.onTimeRate === null ? "No chores yet" : "This month",
    },
  ]
}

/** The medals row: up to {@code max} medals, then "+N" for the rest. */
export function medalRow<T>(medals: readonly T[], max = 5): { shown: T[]; more: number } {
  return medals.length > max + 1
    ? { shown: medals.slice(0, max), more: medals.length - max }
    : { shown: [...medals], more: 0 }
}

/** "MVP ×2" */
export function awardChipLabel(award: { name: string; count: number }): string {
  return `${award.name} ×${award.count}`
}
