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

type InsightsDay = { day: string; signUps: number; activeUsers: number }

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

export type CspViolation = {
  directive: string
  blockedHost: string
  documentPath: string
  count: number
  firstSeen: string
  lastSeen: string
}

/** Content-Security-Policy reports counted since the backend started (Report-Only mode). */
export type CspSummary = {
  reportOnly: boolean
  since: string
  total: number
  dropped: number
  violations: CspViolation[]
}

export const insightsApi = {
  csp: () => api.get<CspSummary>("/api/insights/csp"),
  funnel: (days: InsightsWindow, method: InsightsMethod, path: InsightsPath) =>
    api.get<InsightsFunnel>(`/api/insights/funnel?days=${days}&method=${method}&path=${path}`),
}
