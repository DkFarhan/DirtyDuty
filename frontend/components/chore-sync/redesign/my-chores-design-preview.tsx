"use client"

import { useEffect, useMemo, useRef, useState } from "react"
import { StaticProgressProvider } from "@/lib/progress/progress-context"
import { StaticThanksProvider } from "@/lib/progress/thanks-context"
import { PREVIEW_COLORS, PREVIEW_VIEWER } from "./home-preview-fixtures"
import type { HomeNavigationDestination, HomeVisualTheme } from "./home-screen-view"
import {
  createMyChoresScenario,
  myChoresPreviewFixture,
  type MyChoresPreviewScenario,
} from "./my-chores-preview-fixtures"
import {
  MyChoresScreenView,
  type MyChoreCardViewModel,
  type MyChoresTab,
  type MyChoresViewModel,
} from "./my-chores-screen-view"
import styles from "./my-chores-design-preview.module.css"

const scenarios: MyChoresPreviewScenario[] = [
  "upcoming",
  "completed",
  "empty-upcoming",
  "empty-completed",
  "loading",
  "error",
  "refresh-error",
  "pending",
]

function isScenario(value: string | null): value is MyChoresPreviewScenario {
  return value !== null && scenarios.includes(value as MyChoresPreviewScenario)
}

export function MyChoresDesignPreview() {
  const [theme, setTheme] = useState<HomeVisualTheme>("dark")
  const [tab, setTab] = useState<MyChoresTab>("upcoming")
  const [captureMode, setCaptureMode] = useState(false)
  const [scenario, setScenario] = useState<MyChoresPreviewScenario>("upcoming")
  const [viewModel, setViewModel] = useState<MyChoresViewModel>(myChoresPreviewFixture)
  const [activeDestination, setActiveDestination] = useState<HomeNavigationDestination>("my-chores")
  const completionTimers = useRef(new Map<string, number>())

  useEffect(() => {
    const params = new URLSearchParams(window.location.search)
    if (params.get("theme") === "light") setTheme("light")
    if (params.get("tab") === "completed") setTab("completed")
    setCaptureMode(params.get("capture") === "1")
    const initialScenario = params.get("state")
    if (isScenario(initialScenario)) {
      setScenario(initialScenario)
      setViewModel(createMyChoresScenario(initialScenario))
      if (initialScenario === "completed" || initialScenario === "empty-completed") {
        setTab("completed")
      }
    }

    return () => {
      for (const timer of completionTimers.current.values()) window.clearTimeout(timer)
      completionTimers.current.clear()
    }
  }, [])

  const selectScenario = (nextScenario: MyChoresPreviewScenario) => {
    for (const timer of completionTimers.current.values()) window.clearTimeout(timer)
    completionTimers.current.clear()
    setScenario(nextScenario)
    setViewModel(createMyChoresScenario(nextScenario))
    if (nextScenario === "completed" || nextScenario === "empty-completed") {
      setTab("completed")
    } else if (nextScenario !== "loading" && nextScenario !== "error") {
      setTab("upcoming")
    }
  }

  const completeChore = (choreId: string) => {
    setViewModel((current) => {
      if (current.status !== "loaded" || current.completingIds.includes(choreId)) return current
      // ChoreCard reads the entry's own card.completing for its disabled "Completing..." button.
      const mark = (entry: MyChoreCardViewModel): MyChoreCardViewModel =>
        entry.id === choreId ? { ...entry, card: { ...entry.card, completing: true } } : entry
      return {
        ...current,
        attentionChore: current.attentionChore && mark(current.attentionChore),
        upcomingChores: current.upcomingChores.map(mark),
        householdJobs: current.householdJobs?.map(mark),
        completingIds: [...current.completingIds, choreId],
      }
    })

    const timer = window.setTimeout(() => {
      // The preview only takes the card away; Completed keeps its fixture rows.
      setViewModel((current) => ({
        ...current,
        attentionChore: current.attentionChore?.id === choreId ? null : current.attentionChore,
        upcomingChores: current.upcomingChores.filter((item) => item.id !== choreId),
        householdJobs: (current.householdJobs ?? []).filter((item) => item.id !== choreId),
        completingIds: current.completingIds.filter((id) => id !== choreId),
      }))
      completionTimers.current.delete(choreId)
    }, 850)
    completionTimers.current.set(choreId, timer)
  }

  const progress = useMemo(
    () => ({
      status: "enabled" as const,
      viewerId: PREVIEW_VIEWER.userId,
      viewerName: PREVIEW_VIEWER.displayName,
      householdId: "preview",
      colorFor: (id: string) => PREVIEW_COLORS[id] ?? "neutral",
    }),
    [],
  )
  const thanks = useMemo(() => ({ viewerId: PREVIEW_VIEWER.userId }), [])

  return (
    <StaticProgressProvider value={progress}>
      <StaticThanksProvider value={thanks}>
        <div className={styles.previewRoot}>
          {!captureMode && (
            <div aria-label="My Chores design preview controls" className={styles.previewControls}>
              <div aria-label="Preview theme" className={styles.themeControls}>
                <button
                  aria-pressed={theme === "dark"}
                  onClick={() => setTheme("dark")}
                  type="button"
                >
                  Dark
                </button>
                <button
                  aria-pressed={theme === "light"}
                  onClick={() => setTheme("light")}
                  type="button"
                >
                  Light
                </button>
              </div>
              <label>
                <span className={styles.visuallyHidden}>Preview state</span>
                <select
                  aria-label="Preview state"
                  onChange={(event) =>
                    selectScenario(event.currentTarget.value as MyChoresPreviewScenario)
                  }
                  value={scenario}
                >
                  {scenarios.map((value) => (
                    <option key={value} value={value}>
                      {value.replaceAll("-", " ")}
                    </option>
                  ))}
                </select>
              </label>
            </div>
          )}
          <MyChoresScreenView
            activeDestination={activeDestination}
            onCompleteChore={completeChore}
            onNavigate={setActiveDestination}
            onRetry={() => {
              setScenario("upcoming")
              setViewModel(myChoresPreviewFixture)
            }}
            onSelectTab={setTab}
            tab={tab}
            theme={theme}
            viewModel={viewModel}
          />
        </div>
      </StaticThanksProvider>
    </StaticProgressProvider>
  )
}
