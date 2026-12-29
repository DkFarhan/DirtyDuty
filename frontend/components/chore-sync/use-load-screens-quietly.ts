"use client"

import { useEffect } from "react"
import type { LazyScreen } from "./lazy-screen"

/** Time for the first screen's own requests before the first quiet fetch, and between two, in ms. */
const FIRST_AFTER_MS = 2000
const NEXT_AFTER_MS = 100

function savesData() {
  const { connection } = navigator as Navigator & { connection?: { saveData?: boolean } }
  return (
    connection?.saveData === true ||
    window.matchMedia?.("(prefers-reduced-data: reduce)").matches === true
  )
}

/** Runs {@link work} after {@link delay}, once the page has nothing better to do. */
function whenIdle(work: () => void, delay: number) {
  let idle: number | undefined
  const timer = window.setTimeout(() => {
    // Safari on the iPhone has no requestIdleCallback.
    if (typeof window.requestIdleCallback !== "function") work()
    else idle = window.requestIdleCallback(work, { timeout: 5000 })
  }, delay)
  return () => {
    window.clearTimeout(timer)
    if (idle !== undefined) window.cancelIdleCallback(idle)
  }
}

/**
 * While {@link active}, fetches the files of {@link screens} one after another in the background, so
 * opening one never waits and works offline. Not when the browser asks to save data. After one
 * that can't be fetched it stops until the connection is back: opening a screen fetches its file
 * anyway.
 */
export function useLoadScreensQuietly(screens: readonly LazyScreen<never>[], active: boolean) {
  useEffect(() => {
    if (!active || savesData()) return
    let cancel = () => {}
    let stopped = false
    let loading = false
    /** The connection came back while a file was loading: if that load fails, try once more. */
    let cameBack = false
    const next = (delay: number) => {
      cancel = whenIdle(() => {
        const screen = screens.find((candidate) => !candidate.isLoaded())
        if (!screen) return
        loading = true
        cameBack = false
        screen.load().then(
          () => {
            loading = false
            if (!stopped) next(NEXT_AFTER_MS)
          },
          () => {
            loading = false
            if (cameBack && !stopped) next(FIRST_AFTER_MS)
          },
        )
      }, delay)
    }
    next(FIRST_AFTER_MS)
    const onOnline = () => {
      if (loading) {
        cameBack = true
        return
      }
      cancel()
      next(FIRST_AFTER_MS)
    }
    window.addEventListener("online", onOnline)
    return () => {
      stopped = true
      cancel()
      window.removeEventListener("online", onOnline)
    }
  }, [active, screens])
}
