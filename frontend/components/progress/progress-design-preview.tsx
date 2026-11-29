"use client"

import { useEffect, useMemo, useState } from "react"
import { StaticProgressProvider } from "@/lib/progress/progress-context"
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

/** Dev-only: the Progress tab from fixtures, every state, both themes (?scenario=…&theme=…). */
export function ProgressDesignPreview() {
  const [scenario, setScenario] = useState<ProgressPreviewScenario>("five")
  const [theme, setTheme] = useState<"light" | "dark">("dark")
  const [controls, setControls] = useState(true)

  useEffect(() => {
    const params = new URLSearchParams(window.location.search)
    const requested = params.get("scenario")
    if (isScenario(requested)) setScenario(requested)
    if (params.get("theme") === "light") setTheme("light")
    if (params.get("capture") === "1") setControls(false)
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
  const providerValue = useMemo(
    () => ({
      me: fixture.me ?? ({} as never),
      viewerId: PREVIEW_VIEWER,
      viewerName: "Alex",
      householdId: "preview-household",
      householdName: "The Common Room",
      timeZone: "UTC",
      colorFor: previewColorFor,
    }),
    [fixture.me],
  )

  return (
    <StaticProgressProvider value={providerValue}>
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
        </div>
      )}
    </StaticProgressProvider>
  )
}
