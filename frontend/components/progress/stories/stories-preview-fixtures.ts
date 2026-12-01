import type {
  ProgressHallOfFame,
  ProgressRecap,
  ProgressTrophyCase,
  ProgressWelcome,
  RecapOutcome,
  RevealMedal,
} from "@/lib/progress/api"
import { TROPHY_LOCKED } from "../trophy-preview-fixtures"

/** Fixtures for the Phase 8 stories in /design-preview/progress, copy as in Figma. */

const MEDALS: RevealMedal[] = [
  {
    key: "takeovers",
    tier: 1,
    name: "Sidekick",
    reason: "You took over a chore for a housemate.",
    earnedAt: "2026-07-14T18:00:00Z",
    rarest: false,
  },
  {
    key: "thanks_received",
    tier: 1,
    name: "Appreciated",
    reason: "Your housemates thanked you 5 times.",
    earnedAt: "2026-08-02T18:00:00Z",
    rarest: false,
  },
  {
    key: "early_bird",
    tier: 1,
    name: "Early Bird",
    reason: "You finished 10 chores at least 12 hours early.",
    earnedAt: "2026-08-20T18:00:00Z",
    rarest: false,
  },
  {
    key: "first_responder",
    tier: 1,
    name: "First Responder",
    reason: "You answered a Needs doing within 2 hours.",
    earnedAt: "2026-09-09T18:00:00Z",
    rarest: false,
  },
  {
    key: "clutch_saves",
    tier: 1,
    name: "Clutch Player",
    reason: "You saved the house’s week at the last minute.",
    earnedAt: "2026-10-05T18:00:00Z",
    rarest: false,
  },
  {
    key: "comeback_kid",
    tier: 1,
    name: "Comeback Kid",
    reason: "You rebuilt your streak to 3 weeks.",
    earnedAt: "2026-10-26T18:00:00Z",
    rarest: false,
  },
  {
    key: "flawless",
    tier: 2,
    name: "Flawless ×5",
    reason: "Five weeks with nothing late.",
    earnedAt: "2026-11-16T12:00:00Z",
    rarest: true,
  },
]

export function welcomePreview(reveal: boolean): ProgressWelcome {
  const medals = reveal ? MEDALS : [MEDALS[6]]
  return {
    show: true,
    start: {
      totalChores: 214,
      joinedMonth: "2026-03-01",
      level: 12,
      rank: "Regular",
      rankTier: 0,
      totalPoints: 3520,
      weekCounted: 6,
      weekDone: 4,
      streak: 6,
      orb: "steadfast",
      medalsUnlocked: medals.length,
      rarest: MEDALS[6],
      title: { key: "spec:floors:2", name: "Mop Master", kind: "SPECIALITY" },
    },
    medals,
    revealMedals: reveal,
    cabinet: { earnedCount: medals.length, toUnlock: 2, closestNext: "Backup Hero" },
  }
}

const OUTCOME_WEEK: Record<RecapOutcome, ProgressRecap["yourWeek"]> = {
  CLEAN: {
    outcome: "CLEAN",
    points: 340,
    chores: 12,
    unfinished: 0,
    onTimeRate: 0.92,
    streakAfter: 7,
    nextOrb: { orb: "unbroken", weeksToGo: 1, current: 7, target: 8 },
  },
  SHIELD_USED: {
    outcome: "SHIELD_USED",
    points: 260,
    chores: 10,
    unfinished: 1,
    onTimeRate: 0.9,
    streakAfter: 7,
    nextOrb: { orb: "unbroken", weeksToGo: 1, current: 7, target: 8 },
  },
  BROKEN: {
    outcome: "BROKEN",
    points: 150,
    chores: 6,
    unfinished: 2,
    onTimeRate: 0.83,
    streakAfter: 0,
    nextOrb: { orb: "spark", weeksToGo: 1, current: 0, target: 1 },
  },
  FROZEN: {
    outcome: "FROZEN",
    points: 0,
    chores: 0,
    unfinished: 0,
    onTimeRate: null,
    streakAfter: 7,
    nextOrb: { orb: "unbroken", weeksToGo: 1, current: 7, target: 8 },
  },
}

export function recapPreview(outcome: RecapOutcome, solo = false): ProgressRecap {
  return {
    weekStart: "2026-11-23",
    yourWeek: OUTCOME_WEEK[outcome],
    house: solo
      ? null
      : {
          outcome: "MET",
          done: 33,
          due: 35,
          rate: 0.9429,
          goal: 0.9,
          stage: "radiant",
          streak: 9,
          members: [
            { userId: "user-sam", displayName: "Sam", done: 10 },
            { userId: "user-alex", displayName: "Alex", done: 12 },
            { userId: "user-maya", displayName: "Maya", done: 8 },
            { userId: "user-rubayet", displayName: "Rubayet", done: 3 },
          ],
        },
    ranking: solo
      ? null
      : {
          place: 2,
          ranked: 4,
          points: 340,
          leader: { userId: "user-sam", displayName: "Sam", points: 420, place: 1 },
          gap: 80,
          choresToClose: 2,
          top: [
            { userId: "user-sam", displayName: "Sam", points: 420, place: 1 },
            { userId: "user-alex", displayName: "Alex", points: 340, place: 2 },
            { userId: "user-maya", displayName: "Maya", points: 310, place: 3 },
          ],
          thanks: 3,
          takeovers: 1,
          cleanBonus: outcome === "CLEAN" ? 25 : 0,
        },
    records: {
      newRecords:
        outcome === "CLEAN"
          ? [
              { key: "POINTS", value: 340 },
              { key: "CHORES", value: 12 },
            ]
          : [],
      thisWeek: {
        chores: 6,
        firstDue: "2026-11-30",
        nextOrb: OUTCOME_WEEK[outcome].nextOrb,
      },
    },
  }
}

/** The recap's "today" in previews: Monday Nov 30, after the close. */
export const RECAP_PREVIEW_NOW = new Date("2026-11-30T15:00:00Z")

/** A new house: nothing awarded yet (Figma 487:862). */
export const HALL_EMPTY_PREVIEW: ProgressHallOfFame = {
  months: [],
  allTime: [],
  upcoming: {
    month: "2026-11-01",
    closesAt: "2026-12-01T12:00:00Z",
    yourChores: 9,
    qualifyAt: 3,
  },
}

/** The Hall's "now" in previews: three days before the first awards. */
export const HALL_EMPTY_NOW = Date.parse("2026-11-28T10:00:00Z")

/** No medal yet, for the first-week state (Figma 487:423). */
export const TROPHY_NONE: ProgressTrophyCase = {
  ...TROPHY_LOCKED,
  earnedCount: 0,
  centrepiece: null,
  earned: [],
  closestToNext: [],
  stillToEarn: [
    {
      key: "takeovers",
      family: "Takeovers",
      name: "Sidekick",
      howToEarn: "Take over one chore for a housemate.",
      target: 1,
    },
    ...TROPHY_LOCKED.stillToEarn,
  ],
}
