"use client"

import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from "react"
import { ApiError } from "@/lib/auth/api"
import { useAuth } from "@/lib/auth/auth-context"
import { useChoreSync } from "@/lib/chore-sync/store"
import { householdChoreResource, useDataSync } from "@/lib/data-sync/data-sync-context"
import { householdApi } from "@/lib/household/api"
import { joinOrderColors } from "@/lib/household/calendar"
import { memberInitials } from "@/lib/names"
import type { Household } from "@/lib/household/api"
import { useHouseholds } from "@/lib/household/household-context"
import { useRetryOnReturn } from "@/lib/use-retry-on-return"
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
  /**
   * Goes up when a screen that is already open should read its Progress data again: after a
   * completion, a focus or refresh(). Not for the /me that opening a tab asks for, as the opened
   * screen has just loaded its own data at that same moment.
   */
  dataRevision: number
  householdId: string | null
  householdName: string
  /** The active household (its role decides who may invite); null without one. */
  household: Household | null
  timeZone: string
  viewerId: string | null
  viewerName: string
  /** The member's colour token by join order (calendar colours); "neutral" when unknown. */
  colorFor: (userId: string) => string
  /** A member's avatar letters, two when housemates share an initial (F63); null if unknown. */
  initialsFor?: (userId: string) => string | null
  refresh: () => void
  /** Opens Profile (the avatar ring is the way in while Progress is on). */
  openProfile: () => void
}

const DISABLED: ProgressContextValue = {
  status: "disabled",
  enabled: false,
  me: null,
  dataRevision: 0,
  householdId: null,
  householdName: "",
  household: null,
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

/** Data is kept with the user and household it was loaded for, and only shown for that pair. */
type Keyed<T> = { key: string } & T

function keyOf(userId: string | null | undefined, householdId: string | null) {
  return userId && householdId ? `${userId}:${householdId}` : null
}

export function ProgressProvider({ children }: { children: React.ReactNode }) {
  const { user } = useAuth()
  const { activeHousehold } = useHouseholds()
  const { screen, navigate } = useChoreSync()
  const householdId = activeHousehold?.id ?? null
  const userId = user?.userId ?? null
  const key = keyOf(userId, householdId)
  const { revision: choreRevision } = useDataSync(
    householdId ? householdChoreResource(householdId) : "progress:no-household",
  )
  const [loaded, setLoaded] = useState<Keyed<{
    status: ProgressStatus
    me: ProgressMe | null
    dataRevision: number
  }> | null>(null)
  const [colors, setColors] = useState<Keyed<{
    byUser: Map<string, string>
    initials: Map<string, string>
  }> | null>(null)
  const [refreshTick, setRefreshTick] = useState(0)
  const sequence = useRef(0)
  const refresh = useCallback(() => setRefreshTick((tick) => tick + 1), [])

  // Main tabs refetch when they open, so the ring and the tab are current. Not while the first
  // load below is still on its way (the app opening on Home): that one is just as current.
  const onMainTab = (MAIN_TABS as readonly string[]).includes(screen)
  const shownScreen = useRef(screen)
  const askedByTab = useRef(false)
  const answered = loaded !== null && loaded.key === key
  useEffect(() => {
    if (shownScreen.current === screen) return
    shownScreen.current = screen
    if (!onMainTab || !answered) return
    askedByTab.current = true
    refresh()
  }, [answered, onMainTab, screen, refresh])

  useEffect(() => {
    const onFocus = () => refresh()
    window.addEventListener("focus", onFocus)
    return () => window.removeEventListener("focus", onFocus)
  }, [refresh])

  // A different user or household: drop what was loaded for the previous one at once. (The value
  // below already ignores data for another key; this also frees it.)
  useEffect(() => {
    setLoaded((previous) => (previous && previous.key !== key ? null : previous))
    setColors((previous) => (previous && previous.key !== key ? null : previous))
  }, [key])

  // /me: published as soon as it answers.
  useEffect(() => {
    if (!householdId || !key) return
    const request = ++sequence.current
    const byTab = askedByTab.current
    askedByTab.current = false
    let live = true
    progressApi
      .me(householdId)
      .then((me) => {
        if (!live || request !== sequence.current) return
        setLoaded((previous) => {
          const known = previous?.key === key ? previous : null
          // The week may have turned while the tab opened: its data was asked for the old one.
          const sameWeek = known?.me?.thisWeek.weekStart === me.thisWeek.weekStart
          const revision = known?.dataRevision ?? 0
          return {
            key,
            status: "enabled",
            me,
            dataRevision: byTab && sameWeek ? revision : revision + 1,
          }
        })
      })
      .catch((cause: unknown) => {
        if (!live || request !== sequence.current) return
        const notEnabled = cause instanceof ApiError && cause.status === 404
        setLoaded((previous) => {
          if (notEnabled) return { key, status: "disabled", me: null, dataRevision: 0 }
          // A failed refresh keeps what we knew for this user and household.
          if (previous?.key === key && previous.status === "enabled") return previous
          return { key, status: "error", me: null, dataRevision: 0 }
        })
      })
    return () => {
      live = false
    }
  }, [householdId, key, refreshTick, choreRevision])

  useRetryOnReturn(loaded?.status === "error", refresh)

  // Member colours: separate and best-effort. Faces stay neutral until they arrive (or if this
  // fails); it never holds Progress back. Re-read on refresh(), on household changes and when the
  // viewer renames themselves, so initials follow renames (the key and live guards still apply).
  const enabledHere = loaded?.key === key && loaded.status === "enabled"
  const viewerDisplayName = user?.displayName ?? ""
  useEffect(() => {
    if (!householdId || !key || !enabledHere) return
    let live = true
    householdApi
      .members(householdId)
      .then((members) => {
        if (!live) return
        // Join order, as the household calendar colours members.
        setColors({ key, byUser: joinOrderColors(members), initials: memberInitials(members) })
      })
      .catch(() => {
        // Neutral faces; everything else still works.
      })
    return () => {
      live = false
    }
  }, [enabledHere, householdId, key, refreshTick, choreRevision, viewerDisplayName])

  const value = useMemo<ProgressContextValue>(() => {
    const current = loaded && loaded.key === key ? loaded : null
    const status: ProgressStatus = !householdId ? "disabled" : current ? current.status : "loading"
    const byUser = colors && colors.key === key ? colors.byUser : null
    const initials = colors && colors.key === key ? colors.initials : null
    return {
      status,
      enabled: status === "enabled",
      me: current?.me ?? null,
      dataRevision: current?.dataRevision ?? 0,
      householdId,
      householdName: activeHousehold?.name ?? "",
      household: activeHousehold ?? null,
      timeZone: activeHousehold?.timezone ?? "UTC",
      viewerId: userId,
      viewerName: user?.displayName ?? "",
      colorFor: (id: string) => byUser?.get(id) ?? "neutral",
      initialsFor: (id: string) => initials?.get(id) ?? null,
      refresh,
      openProfile: () => navigate("profile"),
    }
  }, [activeHousehold, colors, householdId, key, loaded, navigate, refresh, user, userId])

  return <ProgressContext.Provider value={value}>{children}</ProgressContext.Provider>
}
