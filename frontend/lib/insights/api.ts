import { api } from "@/lib/auth/api"

export type InsightsWindow = 7 | 30 | 90
export type InsightsMethod = "ALL" | "EMAIL" | "GOOGLE"
export type InsightsPath = "ALL" | "CREATED" | "JOINED"

export type InsightsStep = {
  key: string
  count: number
  /** Shares are fractions (0.25 = 25%); null when there is nothing to compare with. */
  pctOfPrevious: number | null
  pctOfVisited: number | null
  pctOfAccount: number | null
  medianSecondsFromPrevious: number | null
}

export type InsightsDay = { day: string; signUps: number; activeUsers: number }

export type InsightsFunnel = {
  days: InsightsWindow
  method: InsightsMethod
  path: InsightsPath
  from: string
  to: string
  beforeSignUp: InsightsStep[]
  visitorsWhoSignedUp: number
  steps: InsightsStep[]
  daily: InsightsDay[]
}

export const insightsApi = {
  funnel: (days: InsightsWindow, method: InsightsMethod, path: InsightsPath) =>
    api.get<InsightsFunnel>(`/api/insights/funnel?days=${days}&method=${method}&path=${path}`),
}
