"use client"

import { useEffect, useMemo, useState } from "react"
import { StaticMomentsProvider } from "@/lib/progress/moments-context"
import { ReducedMotionOverride } from "@/lib/progress/motion"
import { StaticProgressProvider } from "@/lib/progress/progress-context"
import { faceFor } from "@/lib/progress/view-model"
import { MomentPreviewStage } from "./moments/moment-preview-stage"
import {
  momentPreviewLabel,
  momentPreviews,
  type MomentPreview,
} from "./moments/moment-preview-fixtures"
import {
  createProgressPreviewFixture,
  PREVIEW_VIEWER,
  previewColorFor,
  progressPreviewScenarioLabel,
  progressPreviewScenarios,
  type ProgressPreviewScenario,
} from "./progress-preview-fixtures"
import { ProgressScreenView } from "./progress-screen-view"
import styles from "./progress-design-preview.module.css"

function isScenario(value: string | null): value is ProgressPreviewScenario {
  return value !== null && progressPreviewScenarios.includes(value as ProgressPreviewScenario)
}

function isMoment(value: string | null): value is MomentPreview {
  return value !== null && momentPreviews.includes(value as MomentPreview)
}

/**
 * Dev-only: the Progress tab from fixtures, every state, both themes, and the Phase 4 moments over
 * it (?scenario=…&theme=…&moment=…&reduced=1).
 */
export function ProgressDesignPreview() {
  const [scenario, setScenario] = useState<ProgressPreviewScenario>("five")
  const [theme, setTheme] = useState<"light" | "dark">("dark")
  const [controls, setControls] = useState(true)
  const [moment, setMoment] = useState<MomentPreview>("none")
  const [reduced, setReduced] = useState(false)
  // Bumped by Replay: remounts the moment so its motion runs again.
  const [replay, setReplay] = useState(0)
  const [pulseTick, setPulseTick] = useState(0)

  useEffect(() => {
    const params = new URLSearchParams(window.location.search)
    const requested = params.get("scenario")
    if (isScenario(requested)) setScenario(requested)
    if (params.get("theme") === "light") setTheme("light")
    if (params.get("capture") === "1") setControls(false)
    const requestedMoment = params.get("moment")
    if (isMoment(requestedMoment)) setMoment(requestedMoment)
    if (params.get("reduced") === "1") setReduced(true)
  }, [])

  // The app's theme is the .dark/.light class on <html>.
  useEffect(() => {
    const root = document.documentElement
    root.classList.toggle("dark", theme === "dark")
    root.classList.toggle("light", theme === "light")
    root.dataset.theme = theme
    root.style.colorScheme = theme
  }, [theme])

  const fixture = createProgressPreviewFixture(scenario)
  // Loading and error carry no /me and their real status, so the nav shows today's tabs, as the
  // app does until /me answers.
  const providerValue = useMemo(
    () => ({
      status:
        fixture.state === "ready"
          ? ("enabled" as const)
          : fixture.state === "loading"
            ? ("loading" as const)
            : ("error" as const),
      me: fixture.me,
      viewerId: PREVIEW_VIEWER,
      viewerName: "Alex",
      householdId: "preview-household",
      householdName: "The Common Room",
      timeZone: "UTC",
      colorFor: previewColorFor,
    }),
    [fixture.me, fixture.state],
  )

  const momentsValue = useMemo(() => ({ pulseTick }), [pulseTick])

  return (
    <ReducedMotionOverride value={reduced}>
      <div data-pg-reduced={reduced ? "true" : "false"}>
        <StaticProgressProvider value={providerValue}>
          <StaticMomentsProvider value={momentsValue}>
            <ProgressScreenView
              animateEntrance
              colorFor={previewColorFor}
              household={fixture.household}
              householdName="The Common Room"
              key={`${scenario}-${theme}`}
              me={fixture.me}
              onNavigate={() => undefined}
              onOpenProfile={() => undefined}
              onRetry={() => undefined}
              seen={{}}
              state={fixture.state}
              theme={theme}
              timeZone="UTC"
              viewerId={PREVIEW_VIEWER}
              viewerName="Alex"
            />
            <MomentPreviewStage
              colors={faceFor(previewColorFor(PREVIEW_VIEWER))}
              initial="A"
              key={`${moment}-${replay}-${theme}-${reduced}`}
              moment={moment}
              onPulse={() => setPulseTick((tick) => tick + 1)}
            />
            {controls && (
              <div className={styles.controls}>
                <select
                  aria-label="Scenario"
                  onChange={(event) => setScenario(event.target.value as ProgressPreviewScenario)}
                  value={scenario}
                >
                  {progressPreviewScenarios.map((item) => (
                    <option key={item} value={item}>
                      {progressPreviewScenarioLabel[item]}
                    </option>
                  ))}
                </select>
                <button onClick={() => setTheme(theme === "dark" ? "light" : "dark")} type="button">
                  {theme === "dark" ? "Light" : "Dark"}
                </button>
                <select
                  aria-label="Moment"
                  onChange={(event) => setMoment(event.target.value as MomentPreview)}
                  value={moment}
                >
                  {momentPreviews.map((item) => (
                    <option key={item} value={item}>
                      {momentPreviewLabel[item]}
                    </option>
                  ))}
                </select>
                <button onClick={() => setReplay((count) => count + 1)} type="button">
                  Replay
                </button>
                <label>
                  <input
                    checked={reduced}
                    onChange={(event) => setReduced(event.target.checked)}
                    type="checkbox"
                  />{" "}
                  Reduce motion
                </label>
              </div>
            )}
          </StaticMomentsProvider>
        </StaticProgressProvider>
      </div>
    </ReducedMotionOverride>
  )
}
