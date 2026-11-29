"use client"

import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from "react"
import { ApiError } from "@/lib/auth/api"
import { useAuth } from "@/lib/auth/auth-context"
import { useChoreSync } from "@/lib/chore-sync/store"
import { householdChoreResource, useDataSync } from "@/lib/data-sync/data-sync-context"
import { householdApi } from "@/lib/household/api"
import { MEMBER_COLORS } from "@/lib/household/calendar"
import { useHouseholds } from "@/lib/household/household-context"
import { progressApi, type ProgressMe } from "./api"

/**
 * "enabled": /progress/me answered 200 for the current household. "disabled": 404 (the household's
 * progress_enabled flag is off). "error": the first load failed; navigation treats it as disabled
 * so nothing breaks. A failed refresh keeps the last known state rather than flipping the tabs.
 */
export type ProgressStatus = "loading" | "enabled" | "disabled" | "error"

export const MAIN_TABS = ["dashboard", "my-chores", "board", "household", "progress"] as const

type ProgressContextValue = {
  status: ProgressStatus
  /** True only while status is "enabled". */
  enabled: boolean
  me: ProgressMe | null
  householdId: string | null
  householdName: string
  timeZone: string
  viewerId: string | null
  viewerName: string
  /** The member's colour token by join order (calendar colours); "neutral" when unknown. */
  colorFor: (userId: string) => string
  refresh: () => void
  /** Opens Profile (the avatar ring is the way in while Progress is on). */
  openProfile: () => void
}

const DISABLED: ProgressContextValue = {
  status: "disabled",
  enabled: false,
  me: null,
  householdId: null,
  householdName: "",
  timeZone: "UTC",
  viewerId: null,
  viewerName: "",
  colorFor: () => "neutral",
  refresh: () => {},
  openProfile: () => {},
}

const ProgressContext = createContext<ProgressContextValue>(DISABLED)

/** The Progress state; without a provider (tests, previews) Progress is simply off. */
export function useProgress() {
  return useContext(ProgressContext)
}

/** Whether the bottom nav shows Progress (and Profile moves behind the avatar ring). */
export function useProgressEnabled() {
  return useContext(ProgressContext).enabled
}

/**
 * A fixed Progress state, for design previews and tests (no fetching). Anything not given is the
 * "off" default.
 */
export function StaticProgressProvider({
  value,
  children,
}: {
  value: Partial<ProgressContextValue>
  children: React.ReactNode
}) {
  const merged = useMemo<ProgressContextValue>(() => {
    const status = value.status ?? (value.me ? "enabled" : "disabled")
    return { ...DISABLED, ...value, status, enabled: status === "enabled" }
  }, [value])
  return <ProgressContext.Provider value={merged}>{children}</ProgressContext.Provider>
}

type Loaded = {
  householdId: string
  status: ProgressStatus
  me: ProgressMe | null
  colors: Map<string, string>
}

export function ProgressProvider({ children }: { children: React.ReactNode }) {
  const { user } = useAuth()
  const { activeHousehold } = useHouseholds()
  const { screen, navigate } = useChoreSync()
  const householdId = activeHousehold?.id ?? null
  const { revision: choreRevision } = useDataSync(
    householdId ? householdChoreResource(householdId) : "progress:no-household",
  )
  const [loaded, setLoaded] = useState<Loaded | null>(null)
  const [refreshTick, setRefreshTick] = useState(0)
  const sequence = useRef(0)
  const refresh = useCallback(() => setRefreshTick((tick) => tick + 1), [])

  // Main tabs refetch when they open, so the ring and the tab are current.
  const onMainTab = (MAIN_TABS as readonly string[]).includes(screen)
  useEffect(() => {
    if (onMainTab) refresh()
  }, [onMainTab, screen, refresh])

  useEffect(() => {
    const onFocus = () => refresh()
    window.addEventListener("focus", onFocus)
    return () => window.removeEventListener("focus", onFocus)
  }, [refresh])

  useEffect(() => {
    if (!householdId || !user) return
    const request = ++sequence.current
    let live = true
    progressApi
      .me(householdId)
      .then(async (me) => {
        let colors = new Map<string, string>()
        try {
          const members = await householdApi.members(householdId)
          // Join order, as the household calendar colours members.
          const ordered = [...members].sort(
            (a, b) =>
              (a.joinedAt ?? "").localeCompare(b.joinedAt ?? "") ||
              a.userId.localeCompare(b.userId),
          )
          colors = new Map(
            ordered.map((member, index) => [
              member.userId,
              MEMBER_COLORS[index % MEMBER_COLORS.length],
            ]),
          )
        } catch {
          // Faces fall back to the neutral colour; the rest still works.
        }
        if (!live || request !== sequence.current) return
        setLoaded({ householdId, status: "enabled", me, colors })
      })
      .catch((cause: unknown) => {
        if (!live || request !== sequence.current) return
        const notEnabled = cause instanceof ApiError && cause.status === 404
        setLoaded((previous) => {
          if (notEnabled) return { householdId, status: "disabled", me: null, colors: new Map() }
          // A failed refresh keeps what we knew for this household.
          if (previous?.householdId === householdId && previous.status === "enabled") {
            return previous
          }
          return { householdId, status: "error", me: null, colors: new Map() }
        })
      })
    return () => {
      live = false
    }
  }, [householdId, user, refreshTick, choreRevision])

  const value = useMemo<ProgressContextValue>(() => {
    const current = loaded && loaded.householdId === householdId ? loaded : null
    const status: ProgressStatus = !householdId ? "disabled" : current ? current.status : "loading"
    const colors = current?.colors ?? new Map<string, string>()
    return {
      status,
      enabled: status === "enabled",
      me: current?.me ?? null,
      householdId,
      householdName: activeHousehold?.name ?? "",
      timeZone: activeHousehold?.timezone ?? "UTC",
      viewerId: user?.userId ?? null,
      viewerName: user?.displayName ?? "",
      colorFor: (userId: string) => colors.get(userId) ?? "neutral",
      refresh,
      openProfile: () => navigate("profile"),
    }
  }, [activeHousehold, householdId, loaded, navigate, refresh, user])

  return <ProgressContext.Provider value={value}>{children}</ProgressContext.Provider>
}
