"use client"

import { useCallback, useEffect, useRef, useState } from "react"
import type { Theme } from "@/components/theme/theme-provider"
import {
  type LoadState,
  type TitleSelection,
  TrophyCaseView,
} from "@/components/progress/trophy-case-view"
import { useChoreSync } from "@/lib/chore-sync/store"
import { progressApi } from "@/lib/progress/api"
import { useProgress } from "@/lib/progress/progress-context"
import { faceFor } from "@/lib/progress/view-model"
import { useRetryOnReturn } from "@/lib/use-retry-on-return"

/** One household's payload, loaded on its own with its own error and retry. */
function useHouseholdLoad<T>(
  householdId: string | null,
  enabled: boolean,
  fetch: (householdId: string) => Promise<T>,
) {
  const [loaded, setLoaded] = useState<{ householdId: string; data: T } | null>(null)
  const [failed, setFailed] = useState(false)
  const sequence = useRef(0)

  const load = useCallback(() => {
    if (!householdId) return
    const request = ++sequence.current
    setFailed(false)
    fetch(householdId)
      .then((data) => {
        if (request === sequence.current) setLoaded({ householdId, data })
      })
      .catch(() => {
        if (request === sequence.current) setFailed(true)
      })
  }, [fetch, householdId])

  useEffect(() => {
    if (enabled) load()
  }, [enabled, load])

  useRetryOnReturn(failed, load)

  /** Replaces the data (a save's response), dropping any load still in flight. */
  const replace = useCallback((forHousehold: string, data: T) => {
    sequence.current++
    setFailed(false)
    setLoaded({ householdId: forHousehold, data })
  }, [])

  const data = loaded && loaded.householdId === householdId ? loaded.data : null
  const state: LoadState = data ? "ready" : failed ? "error" : "loading"
  return { data, state, load, replace }
}

/** The trophy case: medals and the title picker, loaded for the current household. */
export function TrophyCaseScreen({ theme = "light" }: { theme?: Exclude<Theme, "system"> }) {
  const { navigate, redirect, trophyTab, openTrophyCase } = useChoreSync()
  const progress = useProgress()
  const { status, householdId, viewerId, refresh } = progress
  const enabled = status === "enabled"
  const trophy = useHouseholdLoad(householdId, enabled, progressApi.trophyCase)
  const titles = useHouseholdLoad(householdId, enabled, progressApi.titles)
  const [selection, setSelection] = useState<TitleSelection | null>(null)
  const [saving, setSaving] = useState(false)
  const [saveError, setSaveError] = useState<string | null>(null)

  useEffect(() => {
    // Replaces the entry, so a reload restoring this screen adds no history entry.
    if (status === "disabled") redirect("dashboard")
  }, [redirect, status])

  const { replace: replaceTitles } = titles
  const wear = useCallback(() => {
    if (!householdId || !selection) return
    setSaving(true)
    setSaveError(null)
    // A null key wears the suggested title and follows the suggestion as it changes.
    progressApi
      .chooseTitle(householdId, selection.key)
      .then((saved) => {
        replaceTitles(householdId, saved)
        setSelection(null)
        refresh()
      })
      .catch(() => setSaveError("We couldn’t save your title. Try again."))
      .finally(() => setSaving(false))
  }, [householdId, refresh, replaceTitles, selection])

  return (
    <TrophyCaseView
      face={faceFor(viewerId ? progress.colorFor(viewerId) : null)}
      onBack={() => navigate("progress")}
      onRetry={(tab) => {
        if (status === "error") refresh()
        else if (tab === "medals") trophy.load()
        else titles.load()
      }}
      onSelect={(key) => {
        setSelection({ key })
        setSaveError(null)
      }}
      onTab={(tab) => openTrophyCase(tab)}
      onWear={wear}
      rankTier={progress.me?.rankTier ?? 0}
      saveError={saveError}
      saving={saving}
      selection={selection}
      // A failed /me never enables the loads: show retry, not an endless skeleton.
      state={
        status === "error"
          ? { medals: "error", titles: "error" }
          : { medals: trophy.state, titles: titles.state }
      }
      tab={trophyTab}
      theme={theme}
      titles={titles.data}
      trophy={trophy.data}
      viewerName={progress.viewerName}
    />
  )
}
