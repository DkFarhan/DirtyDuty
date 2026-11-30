"use client"

import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import type { Theme } from "@/components/theme/theme-provider"
import { ProgressScreenView } from "@/components/progress/progress-screen-view"
import { useChoreSync } from "@/lib/chore-sync/store"
import { progressApi, type ProgressHousehold } from "@/lib/progress/api"
import { readSeen, writeSeen, type SeenValues } from "@/lib/progress/last-seen"
import { useProgress } from "@/lib/progress/progress-context"
import { houseCard, levelCard, ringProgress } from "@/lib/progress/view-model"

/** The rise-in plays on the first open of the Progress tab per app session. */
let openedThisSession = false

export function ProgressScreen({ theme = "light" }: { theme?: Exclude<Theme, "system"> }) {
  const { navigate } = useChoreSync()
  const progress = useProgress()
  const { status, me, householdId, viewerId, refresh } = progress
  // Kept with the household it was loaded for: after a switch the old standings are never shown.
  const [loadedHousehold, setLoadedHousehold] = useState<{
    householdId: string
    data: ProgressHousehold
  } | null>(null)
  const [failedHouseholdId, setFailedHouseholdId] = useState<string | null>(null)
  const household =
    loadedHousehold && loadedHousehold.householdId === householdId ? loadedHousehold.data : null
  const householdError = failedHouseholdId !== null && failedHouseholdId === householdId
  // Last-seen values for this user and household (re-read when either changes).
  const seen = useMemo<SeenValues>(() => readSeen(viewerId, householdId), [viewerId, householdId])
  const [animateEntrance] = useState(() => !openedThisSession)
  const sequence = useRef(0)

  useEffect(() => {
    openedThisSession = true
  }, [])

  // Progress switched off (or never on) for this household: back to Home.
  useEffect(() => {
    if (status === "disabled") navigate("dashboard")
  }, [navigate, status])

  const loadHousehold = useCallback(() => {
    if (!householdId) return
    const request = ++sequence.current
    progressApi
      .household(householdId)
      .then((result) => {
        if (request !== sequence.current) return
        setLoadedHousehold({ householdId, data: result })
        setFailedHouseholdId(null)
      })
      .catch(() => {
        if (request !== sequence.current) return
        setFailedHouseholdId(householdId)
      })
  }, [householdId])

  // Reload with /me: it refreshes on focus, on tab changes and after a chore is completed.
  useEffect(() => {
    if (status === "enabled") loadHousehold()
  }, [loadHousehold, me, status])

  // Remember what was shown, so next time the fills start from here.
  useEffect(() => {
    if (!me) return
    writeSeen(viewerId, householdId, {
      ring: ringProgress(me.thisWeek.counted, me.thisWeek.done),
      level: levelCard(me).fraction,
      points: me.totalPoints,
      ...(household ? { house: houseCard(household).fraction } : {}),
    })
  }, [household, householdId, me, viewerId])

  const state =
    status === "error" || (householdError && !household)
      ? "error"
      : me && household
        ? "ready"
        : "loading"

  return (
    <ProgressScreenView
      animateEntrance={animateEntrance}
      colorFor={progress.colorFor}
      household={household}
      householdName={progress.householdName}
      me={me}
      onNavigate={navigate}
      onOpenProfile={progress.openProfile}
      onRetry={() => {
        setFailedHouseholdId(null)
        refresh()
        loadHousehold()
      }}
      seen={seen}
      state={state}
      theme={theme}
      timeZone={progress.timeZone}
      viewerId={viewerId}
      viewerName={progress.viewerName}
    />
  )
}
