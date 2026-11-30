"use client"

import { useCallback, useEffect, useRef, useState } from "react"
import type { Theme } from "@/components/theme/theme-provider"
import { TrophyCaseView } from "@/components/progress/trophy-case-view"
import { useChoreSync } from "@/lib/chore-sync/store"
import { progressApi, type ProgressTitles, type ProgressTrophyCase } from "@/lib/progress/api"
import { useProgress } from "@/lib/progress/progress-context"
import { faceFor } from "@/lib/progress/view-model"

type Loaded = { householdId: string; trophy: ProgressTrophyCase; titles: ProgressTitles }

/** The trophy case: medals and the title picker, loaded for the current household. */
export function TrophyCaseScreen({ theme = "light" }: { theme?: Exclude<Theme, "system"> }) {
  const { navigate, trophyTab, openTrophyCase } = useChoreSync()
  const progress = useProgress()
  const { status, householdId, viewerId, refresh } = progress
  const [loaded, setLoaded] = useState<Loaded | null>(null)
  const [failed, setFailed] = useState(false)
  const [selectedKey, setSelectedKey] = useState<string | null>(null)
  const [saving, setSaving] = useState(false)
  const [saveError, setSaveError] = useState<string | null>(null)
  const sequence = useRef(0)

  useEffect(() => {
    if (status === "disabled") navigate("dashboard")
  }, [navigate, status])

  const load = useCallback(() => {
    if (!householdId) return
    const request = ++sequence.current
    setFailed(false)
    Promise.all([progressApi.trophyCase(householdId), progressApi.titles(householdId)])
      .then(([trophy, titles]) => {
        if (request === sequence.current) setLoaded({ householdId, trophy, titles })
      })
      .catch(() => {
        if (request === sequence.current) setFailed(true)
      })
  }, [householdId])

  useEffect(() => {
    if (status === "enabled") load()
  }, [load, status])

  const data = loaded && loaded.householdId === householdId ? loaded : null

  const wear = useCallback(() => {
    if (!householdId || !data || !selectedKey) return
    // Wearing the suggested title follows the suggestion as it changes.
    const key = selectedKey === data.titles.suggested.key ? null : selectedKey
    setSaving(true)
    setSaveError(null)
    progressApi
      .chooseTitle(householdId, key)
      .then((titles) => {
        setLoaded((current) =>
          current && current.householdId === householdId ? { ...current, titles } : current,
        )
        setSelectedKey(null)
        refresh()
      })
      .catch(() => setSaveError("We couldn’t save your title. Try again."))
      .finally(() => setSaving(false))
  }, [data, householdId, refresh, selectedKey])

  return (
    <TrophyCaseView
      face={faceFor(viewerId ? progress.colorFor(viewerId) : null)}
      onBack={() => navigate("progress")}
      onRetry={load}
      onSelect={(key) => {
        setSelectedKey(key)
        setSaveError(null)
      }}
      onTab={(tab) => openTrophyCase(tab)}
      onWear={wear}
      rankTier={progress.me?.rankTier ?? 0}
      saveError={saveError}
      saving={saving}
      selectedKey={selectedKey}
      state={failed && !data ? "error" : data ? "ready" : "loading"}
      tab={trophyTab}
      theme={theme}
      titles={data?.titles ?? null}
      trophy={data?.trophy ?? null}
      viewerName={progress.viewerName}
    />
  )
}
