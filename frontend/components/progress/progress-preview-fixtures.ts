import type { ProgressHousehold, ProgressMe, WeekOutcome } from "@/lib/progress/api"
import { orbForWeeks } from "@/lib/progress/orbs"

export const progressPreviewScenarios = [
  "five",
  "three",
  "solo",
  "new-member",
  "streak-9",
  "eternal",
  "loading",
  "error",
] as const

export type ProgressPreviewScenario = (typeof progressPreviewScenarios)[number]

export const progressPreviewScenarioLabel: Record<ProgressPreviewScenario, string> = {
  five: "5 members (podium)",
  three: "3 members (rows)",
  solo: "Solo",
  "new-member": "Brand-new member",
  "streak-9": "9-week streak, 2 shields",
  eternal: "Eternal",
  loading: "Loading",
  error: "Error",
}

export const PREVIEW_VIEWER = "user-alex"
const WEEK = "2026-11-23"

const MEMBERS = [
  { userId: "user-sam", displayName: "Sam", color: "amber" },
  { userId: PREVIEW_VIEWER, displayName: "Alex", color: "teal" },
  { userId: "user-maya", displayName: "Maya", color: "blue" },
  { userId: "user-rubayet", displayName: "Rubayet", color: "coral" },
  { userId: "user-jo", displayName: "Jo", color: "violet" },
]

export function previewColorFor(userId: string) {
  return MEMBERS.find((member) => member.userId === userId)?.color ?? "neutral"
}

function weeksBefore(weeks: number) {
  const date = new Date(`${WEEK}T00:00:00Z`)
  date.setUTCDate(date.getUTCDate() - weeks * 7)
  return date.toISOString().slice(0, 10)
}

function history(outcomes: WeekOutcome[]): ProgressMe["history"] {
  return outcomes.map((outcome, index) => ({
    weekStart: weeksBefore(outcomes.length - index),
    outcome,
  }))
}

function streakFor(current: number, best: number, shields: number, shieldProgress: number) {
  const { current: held, next } = orbForWeeks(current)
  return {
    current,
    best,
    shields,
    shieldProgress,
    currentOrb: held?.orb ?? null,
    nextOrb: next?.orb ?? null,
    weeksToNextOrb: next ? next.weeks - current : null,
    brokenWeek: null,
  }
}

function me(over: Partial<ProgressMe> = {}): ProgressMe {
  return {
    totalPoints: 3520,
    level: 12,
    rank: "Regular",
    rankTier: 0,
    pointsIntoLevel: 220,
    pointsForNextLevel: 540,
    nextRank: { name: "Veteran", level: 15 },
    thisWeek: {
      weekStart: WEEK,
      points: 185,
      onTimeCount: 4,
      lateCount: 0,
      counted: 6,
      done: 4,
    },
    streak: streakFor(6, 9, 2, 1),
    history: history([
      "MISSED",
      "CLEAN",
      "CLEAN",
      "CLEAN",
      "FROZEN",
      "CLEAN",
      "SHIELD_USED",
      "CLEAN",
      "CLEAN",
      "CLEAN",
      "CLEAN",
    ]),
    records: { bestWeekChores: 14, longestStreak: 9, totalChores: 212, onTimeRate: 0.94 },
    chosenTitle: { key: "spec:floors:2", name: "Mop Master", kind: "SPECIALITY" },
    ...over,
  }
}

const TITLES = [
  { key: "spec:dishes:2", name: "Dish Wizard", kind: "SPECIALITY" },
  { key: "spec:floors:2", name: "Mop Master", kind: "SPECIALITY" },
  { key: "award:most_reliable", name: "Most Reliable", kind: "AWARD" },
  { key: "spec:dusting:1", name: "Dust Buster", kind: "SPECIALITY" },
  { key: "rank:recruit", name: "Recruit", kind: "RANK" },
] as const

function household(members: number, over: Partial<ProgressHousehold["house"]> = {}) {
  const points = [215, 185, 160, 120, 95]
  const onTime = [0.88, 1, 0.92, 0.75, null]
  return {
    house: {
      streak: 9,
      best: 9,
      shields: 1,
      perfectWeeks: 1,
      stage: "radiant",
      bestStage: "radiant",
      memberCount: members,
      ...over,
    },
    thisWeek: {
      weekStart: WEEK,
      closesAt: "2026-11-30T12:00:00Z",
      due: 14,
      done: 11,
      rate: 11 / 14,
      goal: 0.9,
    },
    ranking: MEMBERS.slice(0, members).map((member, index) => ({
      userId: member.userId,
      displayName: member.displayName,
      points: points[index],
      onTimeRate: onTime[index],
      rank: index + 1,
      chosenTitle: TITLES[index],
    })),
    lastWeek: null,
  } satisfies ProgressHousehold
}

export type ProgressPreviewFixture = {
  state: "loading" | "error" | "ready"
  me: ProgressMe | null
  household: ProgressHousehold | null
}

export function createProgressPreviewFixture(
  scenario: ProgressPreviewScenario,
): ProgressPreviewFixture {
  switch (scenario) {
    case "five":
      return { state: "ready", me: me(), household: household(5) }
    case "three":
      return { state: "ready", me: me(), household: household(3) }
    case "solo":
      return {
        state: "ready",
        me: me(),
        // A solo home: the house orb follows the member's own streak (Figma 487:6).
        household: {
          ...household(1, {
            streak: me().streak.current,
            best: me().streak.best,
            stage: "bloom",
            bestStage: "radiant",
          }),
          ranking: household(1).ranking.map((entry) => ({ ...entry, userId: PREVIEW_VIEWER })),
        },
      }
    case "new-member":
      return {
        state: "ready",
        // First week (Figma 487:423): nothing done yet, no closed week, no medal.
        me: me({
          totalPoints: 0,
          level: 1,
          rank: "Rookie",
          pointsIntoLevel: 0,
          pointsForNextLevel: 100,
          nextRank: { name: "Recruit", level: 5 },
          thisWeek: {
            weekStart: WEEK,
            points: 0,
            onTimeCount: 0,
            lateCount: 0,
            counted: 3,
            done: 0,
          },
          streak: streakFor(0, 0, 0, 0),
          history: [],
          records: { bestWeekChores: 0, longestStreak: 0, totalChores: 0, onTimeRate: null },
          chosenTitle: null,
        }),
        household: household(4),
      }
    case "streak-9":
      return {
        state: "ready",
        me: me({ streak: streakFor(9, 9, 2, 1) }),
        household: household(5),
      }
    case "eternal":
      return {
        state: "ready",
        me: me({
          totalPoints: 61840,
          level: 50,
          rank: "Mythic",
          rankTier: 3,
          pointsIntoLevel: 2100,
          pointsForNextLevel: null,
          nextRank: null,
          streak: streakFor(56, 56, 2, 3),
          history: history(Array(11).fill("CLEAN")),
          records: { bestWeekChores: 18, longestStreak: 56, totalChores: 1480, onTimeRate: 0.97 },
        }),
        household: household(4, { streak: 54, best: 54, stage: "supernova" }),
      }
    case "loading":
      return { state: "loading", me: null, household: null }
    case "error":
      return { state: "error", me: null, household: null }
  }
}
