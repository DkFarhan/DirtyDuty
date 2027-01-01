"use client"

import { useCallback, useEffect, useRef, useState } from "react"
import type { Theme } from "@/components/theme/theme-provider"
import { HallOfFameView } from "@/components/progress/hall-of-fame-view"
import { useChoreSync } from "@/lib/chore-sync/store"
import { progressApi, type ProgressHallOfFame } from "@/lib/progress/api"
import { useProgress } from "@/lib/progress/progress-context"
import { useRetryOnReturn } from "@/lib/use-retry-on-return"

/** The Hall of Fame: every month's winners for the current household. */
export function HallOfFameScreen({ theme = "light" }: { theme?: Exclude<Theme, "system"> }) {
  const { navigate, redirect } = useChoreSync()
  const progress = useProgress()
  const { status, householdId } = progress
  const [loaded, setLoaded] = useState<{ householdId: string; data: ProgressHallOfFame } | null>(
    null,
  )
  const [failed, setFailed] = useState(false)
  const sequence = useRef(0)

  useEffect(() => {
    // Replaces the entry, so a reload restoring this screen adds no history entry.
    if (status === "disabled") redirect("dashboard")
  }, [redirect, status])

  const load = useCallback(() => {
    if (!householdId) return
    const request = ++sequence.current
    setFailed(false)
    progressApi
      .hallOfFame(householdId)
      .then((data) => {
        if (request === sequence.current) setLoaded({ householdId, data })
      })
      .catch(() => {
        if (request === sequence.current) setFailed(true)
      })
  }, [householdId])

  useEffect(() => {
    if (status === "enabled") load()
  }, [load, status])

  useRetryOnReturn(failed, load)

  const hall = loaded && loaded.householdId === householdId ? loaded.data : null
  return (
    <HallOfFameView
      colorFor={progress.colorFor}
      hall={hall}
      householdName={progress.householdName}
      onBack={() => navigate("progress")}
      onRetry={load}
      timeZone={progress.timeZone}
      // A failed /me never enables the load: show retry, not an endless skeleton.
      state={hall ? "ready" : failed || status === "error" ? "error" : "loading"}
      theme={theme}
    />
  )
}
