import type { ProgressHallOfFame, ProgressWalls, WallMember, WallWinner } from "@/lib/progress/api"
import { PREVIEW_VIEWER } from "./progress-preview-fixtures"

/** Design-preview fixtures for the monthly walls (Figma 469:2, 470:2, 470:102, 471:2). */

const SAM: WallMember = { userId: "user-sam", displayName: "Sam", avatarUrl: null }
const ALEX: WallMember = { userId: PREVIEW_VIEWER, displayName: "Alex", avatarUrl: null }
const MAYA: WallMember = { userId: "user-maya", displayName: "Maya", avatarUrl: null }
const RUBAYET: WallMember = { userId: "user-rubayet", displayName: "Rubayet", avatarUrl: null }

function win(member: WallMember, points: number, onTimeRate: number, helps: number): WallWinner {
  return { member, points, onTimeRate, helps, counted: 12, done: 12 }
}

const OCTOBER_FAME = {
  mvp: win(SAM, 860, 0.91, 3),
  mostReliable: win(ALEX, 640, 0.98, 2),
  bestTeammate: win(MAYA, 520, 0.88, 14),
}

const BASE: Omit<ProgressWalls, "fameState" | "fame" | "shame"> = {
  month: "2026-10-01",
  openMonth: "2026-11-01",
  openMonthClosesAt: "2026-12-01T12:00:00Z",
}

export const wallsPreviews = [
  "awarded",
  "not_enough_members",
  "none_yet",
  "shame_winner",
  "shame_clean",
] as const
export type WallsPreview = (typeof wallsPreviews)[number]

export const wallsPreviewLabel: Record<WallsPreview, string> = {
  awarded: "Walls: awarded",
  not_enough_members: "Walls: not enough members",
  none_yet: "Walls: none yet",
  shame_winner: "Walls: shame winner",
  shame_clean: "Walls: clean month",
}

export function wallsPreview(kind: WallsPreview): ProgressWalls {
  switch (kind) {
    case "not_enough_members":
      return {
        ...BASE,
        fameState: "not_enough_members",
        fame: { mvp: null, mostReliable: null, bestTeammate: null },
        shame: null,
      }
    case "none_yet":
      return {
        ...BASE,
        month: null,
        fameState: "none_yet",
        fame: { mvp: null, mostReliable: null, bestTeammate: null },
        shame: null,
      }
    case "shame_winner":
      return {
        ...BASE,
        fameState: "awarded",
        fame: OCTOBER_FAME,
        shame: {
          state: "winner",
          month: "2026-10-01",
          jokeTitleKey: "dust_bunny",
          jokeTitle: "Dust Bunny of the Month",
          member: RUBAYET,
          unfinished: 3,
        },
      }
    case "shame_clean":
      return {
        ...BASE,
        fameState: "awarded",
        fame: OCTOBER_FAME,
        shame: { state: "clean", month: "2026-10-01" },
      }
    default:
      return { ...BASE, fameState: "awarded", fame: OCTOBER_FAME, shame: null }
  }
}

export const HALL_PREVIEW: ProgressHallOfFame = {
  months: [
    { month: "2026-10-01", ...OCTOBER_FAME },
    {
      month: "2026-09-01",
      mvp: win(SAM, 790, 0.9, 2),
      mostReliable: win(ALEX, 600, 0.97, 1),
      bestTeammate: win(MAYA, 480, 0.86, 9),
    },
    {
      month: "2026-08-01",
      mvp: win(MAYA, 720, 0.88, 4),
      mostReliable: win(ALEX, 610, 0.96, 2),
      bestTeammate: win(SAM, 700, 0.9, 7),
    },
    {
      month: "2026-07-01",
      mvp: win(SAM, 810, 0.92, 3),
      mostReliable: win(RUBAYET, 420, 0.95, 1),
      bestTeammate: win(MAYA, 500, 0.89, 8),
    },
    {
      month: "2026-06-01",
      mvp: win(SAM, 760, 0.9, 3),
      mostReliable: win(ALEX, 580, 0.97, 2),
      bestTeammate: null,
    },
  ],
  allTime: [
    { member: SAM, mvp: 4, mostReliable: 0, bestTeammate: 1, total: 5 },
    { member: ALEX, mvp: 0, mostReliable: 4, bestTeammate: 0, total: 4 },
    { member: MAYA, mvp: 1, mostReliable: 0, bestTeammate: 3, total: 4 },
    { member: RUBAYET, mvp: 0, mostReliable: 1, bestTeammate: 0, total: 1 },
  ],
}
