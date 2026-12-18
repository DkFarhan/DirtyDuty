import type { ProgressHousemate, ProgressTitles, ProgressTrophyCase } from "@/lib/progress/api"

/** Design-preview fixtures for the trophy case and the housemate card (Figma 473:2, 476:2, 468:2). */

export const TROPHY_EARNED: ProgressTrophyCase = {
  earnedCount: 7,
  toUnlockCount: 2,
  centrepiece: {
    key: "flawless",
    family: "Flawless",
    tier: 2,
    maxTier: 3,
    name: "Flawless ×5",
    earnedAt: "2026-10-12T16:00:00Z",
    count: 7,
    unit: "perfect weeks",
  },
  earned: [
    medal("most_reliable", "Most Reliable", "Most Reliable", 1, 1, 1, "wins"),
    medal("early_bird", "Early Bird", "Early Bird", 1, 2, 18, "early chores"),
    medal("takeovers", "Takeovers", "Sidekick", 1, 3, 4, "takeovers"),
    medal("first_responder", "First Responder", "First Responder", 1, 2, 3, "quick answers"),
    medal("thanks_received", "Thanks received", "Appreciated", 1, 3, 12, "thanks"),
    medal("thanks_given", "Thanks given", "Grateful", 1, 2, 14, "thanks"),
    medal("flawless", "Flawless", "Flawless ×5", 2, 3, 7, "perfect weeks"),
  ],
  closestToNext: [
    next("thanks_received", "Thanks received", "Beloved", "Appreciated", 1, 3, 12, 25),
    next("takeovers", "Takeovers", "Backup Hero", "Sidekick", 1, 3, 4, 10),
    next("early_bird", "Early Bird", "Ahead of Time", "Early Bird", 1, 2, 18, 50),
    next("flawless", "Flawless", "Flawless ×20", "Flawless ×5", 2, 3, 7, 20),
  ],
  stillToEarn: [
    {
      key: "clutch_saves",
      family: "Clutch Saves",
      name: "Clutch Player",
      howToEarn:
        "Rescue a housemate's overdue When-needed job on Sunday night when the house is behind.",
      target: 1,
    },
    {
      key: "comeback_kid",
      family: "Comeback Kid",
      name: "Comeback Kid",
      howToEarn: "Rebuild a lost streak to 3 weeks.",
      target: 1,
    },
  ],
}

/** A new member: one medal, everything else still to earn. */
export const TROPHY_LOCKED: ProgressTrophyCase = {
  earnedCount: 1,
  toUnlockCount: 3,
  centrepiece: medal("takeovers", "Takeovers", "Sidekick", 1, 3, 1, "takeover"),
  earned: [medal("takeovers", "Takeovers", "Sidekick", 1, 3, 1, "takeover")],
  closestToNext: [
    next("takeovers", "Takeovers", "Backup Hero", "Sidekick", 1, 3, 1, 10),
    next("early_bird", "Early Bird", "Early Bird", null, 0, 2, 3, 10),
  ],
  stillToEarn: [
    TROPHY_EARNED.stillToEarn[0],
    {
      key: "flawless",
      family: "Flawless",
      name: "Flawless",
      howToEarn: "Finish a week with every chore done on time.",
      target: 1,
    },
    TROPHY_EARNED.stillToEarn[1],
  ],
}

export const TITLES_EARNED: ProgressTitles = {
  chosenKey: "award:most_reliable",
  worn: { key: "award:most_reliable", name: "Most Reliable", kind: "AWARD" },
  suggested: { key: "spec:floors:2", name: "Mop Master", kind: "SPECIALITY" },
  level: 12,
  rank: "Regular",
  groups: [
    {
      key: "suggested",
      name: "Suggested",
      titles: [
        title("spec:floors:2", "Mop Master", "SPECIALITY", "Floors are your top chore this month"),
      ],
    },
    {
      key: "awards",
      name: "Awards",
      titles: [
        title("award:mvp", "MVP", "AWARD", "Earn the most points in a month.", 0, 1),
        title("award:most_reliable", "Most Reliable", "AWARD", "Won October 2026"),
        title(
          "award:best_teammate",
          "Best Teammate",
          "AWARD",
          "Help your housemates the most in a month.",
          0,
          1,
        ),
      ],
    },
    {
      key: "specialities",
      name: "Specialities",
      titles: [
        title("spec:floors:2", "Mop Master", "SPECIALITY", "25 floor chores"),
        title("spec:floors:1", "Mop Rookie", "SPECIALITY", "10 floor chores"),
        title("spec:dishes:1", "Dish Rookie", "SPECIALITY", "10 dish chores"),
        title("spec:laundry:1", "Laundry Rookie", "SPECIALITY", "10 laundry chores"),
        title("spec:all_rounder:1", "Handy Helper", "SPECIALITY", "10 other chores"),
        title("spec:floors:3", "Floor Legend", "SPECIALITY", "31 of 50 floor chores", 31, 50),
      ],
    },
    { key: "rank", name: "Rank", titles: ranks(12) },
  ],
}

export const TITLES_LOCKED: ProgressTitles = {
  chosenKey: null,
  worn: { key: "rank:rookie", name: "Rookie", kind: "RANK" },
  suggested: { key: "rank:rookie", name: "Rookie", kind: "RANK" },
  level: 3,
  rank: "Rookie",
  groups: [
    {
      key: "suggested",
      name: "Suggested",
      titles: [title("rank:rookie", "Rookie", "RANK", "Your rank, until a speciality unlocks")],
    },
    {
      key: "awards",
      name: "Awards",
      titles: TITLES_EARNED.groups[1].titles.map((item) => ({
        ...item,
        unlocked: false,
        current: 0,
        target: 1,
        detail:
          item.key === "award:most_reliable"
            ? "Have the best on-time rate in a month."
            : item.detail,
      })),
    },
    {
      key: "specialities",
      name: "Specialities",
      titles: [
        title("spec:dishes:1", "Dish Rookie", "SPECIALITY", "6 of 10 dish chores", 6, 10),
        title("spec:trash:1", "Bin Runner", "SPECIALITY", "3 of 10 trash chores", 3, 10),
      ],
    },
    { key: "rank", name: "Rank", titles: ranks(3) },
  ],
}

export const HOUSEMATE_PREVIEW: ProgressHousemate = {
  userId: "user-sam",
  displayName: "Sam",
  level: 16,
  rank: "Veteran",
  rankTier: 1,
  title: { key: "spec:dishes:2", name: "Dish Wizard", kind: "SPECIALITY" },
  stats: {
    streak: 6,
    streakOrb: "steadfast",
    weekDone: 4,
    weekCounted: 5,
    weekPoints: 215,
    onTimeRate: 0.94,
  },
  medals: [
    { key: "mvp", tier: 1, name: "MVP" },
    { key: "takeovers", tier: 2, name: "Backup Hero" },
    { key: "thanks_received", tier: 1, name: "Appreciated" },
    { key: "flawless", tier: 2, name: "Flawless ×5" },
    { key: "early_bird", tier: 1, name: "Early Bird" },
    { key: "clutch_saves", tier: 1, name: "Clutch Player" },
    { key: "comeback_kid", tier: 1, name: "Comeback Kid" },
    { key: "thanks_given", tier: 1, name: "Grateful" },
    { key: "first_responder", tier: 1, name: "First Responder" },
  ],
  monthlyAwards: [
    { key: "mvp", name: "MVP", count: 2 },
    { key: "best_teammate", name: "Best Teammate", count: 1 },
  ],
}

function medal(
  key: string,
  family: string,
  name: string,
  tier: number,
  maxTier: number,
  count: number,
  unit: string,
) {
  return { key, family, name, tier, maxTier, count, unit, earnedAt: "2026-11-01T12:00:00Z" }
}

function next(
  key: string,
  family: string,
  name: string,
  previousName: string | null,
  tier: number,
  maxTier: number,
  current: number,
  target: number,
) {
  return { key, family, name, previousName, tier, maxTier, current, target }
}

function title(
  key: string,
  name: string,
  kind: "SPECIALITY" | "AWARD" | "RANK",
  detail: string,
  current: number | null = null,
  target: number | null = null,
) {
  return { key, name, kind, detail, unlocked: current === null, current, target }
}

function ranks(level: number) {
  const all = [
    ["Rookie", 1],
    ["Recruit", 5],
    ["Regular", 10],
    ["Veteran", 15],
    ["Elite", 20],
    ["Guardian", 25],
    ["Champion", 30],
    ["Master", 35],
    ["Legend", 40],
    ["Mythic", 45],
  ] as const
  return all.map(([name, first]) => ({
    key: `rank:${name.toLowerCase()}`,
    name,
    kind: "RANK" as const,
    unlocked: level >= first,
    current: level >= first ? null : level,
    target: level >= first ? null : first,
    detail: `Level ${first}`,
  }))
}
