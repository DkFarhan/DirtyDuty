"use client"

import { useCallback, useEffect, useMemo, useState } from "react"
import { findDashboardAssignment } from "@/lib/household/assignment-state"
import type { CardSurface } from "@/lib/household/card-feedback"
import { StaticProgressProvider } from "@/lib/progress/progress-context"
import { StaticThanksProvider } from "@/lib/progress/thanks-context"
import {
  HomeScreenView,
  type HomeNavigationDestination,
  type HomeVisualTheme,
} from "./home-screen-view"
import { createHomeApplicationViewModel, thanksDetailFor } from "./home-application-adapter"
import {
  homePreviewData,
  PREVIEW_COLORS,
  PREVIEW_NOW,
  PREVIEW_TIME_ZONE,
  PREVIEW_VIEWER,
  type HomePreviewScenario,
} from "./home-preview-fixtures"
import { housemateSheetView } from "./home-today"
import { HousemateChoreSheet } from "./housemate-chore-sheet"
import styles from "./home-design-preview.module.css"

const SCENARIOS: HomePreviewScenario[] = ["busy", "all-done", "no-chores", "first", "alone"]

/**
 * Dev-only Home preview from fixtures. Query: theme=light, capture=1 (no controls),
 * scenario=busy|all-done|no-chores|first|alone, sheet=remind|sent (opens Matthew and Abubakar's
 * chore) or sheet=job (Kazi's turn on Bins to the curb),
 * toast=1 (the Undo toast).
 */
export function HomeDesignPreview() {
  const [theme, setTheme] = useState<HomeVisualTheme>("dark")
  const [captureMode, setCaptureMode] = useState(false)
  const [scenario, setScenario] = useState<HomePreviewScenario>("busy")
  const [sheet, setSheet] = useState<{ id: string; surface: CardSurface } | null>(null)
  const [sentAt, setSentAt] = useState<string | null>(null)
  const [toast, setToast] = useState(false)
  const [fresh, setFresh] = useState(false)
  const [activeDestination, setActiveDestination] = useState<HomeNavigationDestination>("home")

  useEffect(() => {
    const params = new URLSearchParams(window.location.search)
    if (params.get("theme") === "light") setTheme("light")
    setCaptureMode(params.get("capture") === "1")
    const requested = params.get("scenario") as HomePreviewScenario | null
    if (requested && SCENARIOS.includes(requested)) setScenario(requested)
    const sheetParam = params.get("sheet")
    if (sheetParam === "job") setSheet({ id: "bins", surface: "job" })
    else if (sheetParam) setSheet({ id: "organic", surface: "card" })
    if (sheetParam === "remind") setFresh(true)
    if (sheetParam === "sent") setSentAt(new Date(PREVIEW_NOW.getTime() - 3 * 60_000).toISOString())
    setToast(params.get("toast") === "1")
  }, [])

  const data = useMemo(() => {
    const base = homePreviewData(scenario)
    if (!sentAt) {
      if (!fresh) return base
      // sheet=remind: nobody has reminded Matthew yet.
      const today = base.dashboard.today.map((assignment) =>
        assignment.id === "organic" ? { ...assignment, flag: null } : assignment,
      )
      return { ...base, dashboard: { ...base.dashboard, today } }
    }
    const today = base.dashboard.today.map((assignment) =>
      assignment.id === "organic"
        ? { ...assignment, flag: { at: sentAt, byUserId: "alex", byDisplayName: "Alex" } }
        : assignment,
    )
    return { ...base, dashboard: { ...base.dashboard, today } }
  }, [fresh, scenario, sentAt])

  const viewModel = useMemo(
    () =>
      createHomeApplicationViewModel({
        dashboard: data.dashboard,
        householdId: "preview",
        householdName: "The Common Room",
        householdTimezone: PREVIEW_TIME_ZONE,
        currentUserId: PREVIEW_VIEWER.userId,
        displayName: PREVIEW_VIEWER.displayName,
        notificationCount: 3,
        status: "loaded",
        errorMessage: null,
        refreshError: null,
        actionError: null,
        notificationCountError: null,
        completingIds: new Set(),
        pushHealth: { status: "healthy", reason: null, message: null },
        now: PREVIEW_NOW,
        basics: { canManage: true, adding: false, error: null },
        requests: data.requests,
      }),
    [data],
  )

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
  const dismissToast = useCallback(() => {
    if (!captureMode) setToast(false)
  }, [captureMode])
  const sheetAssignment = sheet ? findDashboardAssignment(data.dashboard, sheet.id) : null

  return (
    <StaticProgressProvider value={progress}>
      <StaticThanksProvider value={thanks}>
        <div className={styles.previewRoot}>
          {!captureMode && (
            <div aria-label="Home design preview controls" className={styles.previewControls}>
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
              <select
                aria-label="Scenario"
                onChange={(event) => setScenario(event.target.value as HomePreviewScenario)}
                value={scenario}
              >
                {SCENARIOS.map((name) => (
                  <option key={name} value={name}>
                    {name}
                  </option>
                ))}
              </select>
            </div>
          )}
          <HomeScreenView
            activeDestination={activeDestination}
            onAddChore={() => {}}
            onCompleteChore={() => setToast(true)}
            onNavigate={setActiveDestination}
            onOpenHouseChore={(id, surface) => setSheet({ id, surface })}
            onOpenNotifications={() => setActiveDestination("profile")}
            onRetry={() => {}}
            onUndoChore={() => setToast(false)}
            theme={theme}
            undoToast={
              toast
                ? {
                    id: "preview",
                    message: "Marked done",
                    onUndo: () => setToast(false),
                    onDismiss: dismissToast,
                  }
                : null
            }
            viewModel={viewModel}
          />
          {sheet && sheetAssignment && (
            <HousemateChoreSheet
              onOpenHistory={() => undefined}
              onClose={() => setSheet(null)}
              onComplete={() => {
                setSheet(null)
                setToast(true)
              }}
              onRemind={() => setSentAt(PREVIEW_NOW.toISOString())}
              theme={theme}
              view={housemateSheetView(
                sheetAssignment,
                PREVIEW_VIEWER.userId,
                PREVIEW_TIME_ZONE,
                PREVIEW_NOW.getTime(),
                (assignment) => thanksDetailFor(assignment, PREVIEW_TIME_ZONE, PREVIEW_NOW),
              )}
            />
          )}
        </div>
      </StaticThanksProvider>
    </StaticProgressProvider>
  )
}
