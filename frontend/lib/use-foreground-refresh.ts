"use client"

import { useEffect, useRef } from "react"

/** The longest wait between two tries while they fail. */
export const LONGEST_WAIT_MS = 120_000
/** focus, visibilitychange and online come together when the app comes back: they count as one. */
const TOGETHER_MS = 1000
/** A phone may put a request to sleep with the app and never finish it. */
export const GIVE_UP_MS = 30_000

/** "refused": there is nothing to ask for any more (signed out, not allowed), so it stops. */
export type RefreshResult = "done" | "failed" | "refused"

const canAsk = () => document.visibilityState === "visible" && navigator.onLine

/**
 * While {@link active}, runs `refresh` every `everyMs`, and at once when the app comes back to the
 * front or online. Never two at the same time, and none in the background or offline. After
 * failures it waits longer each time. The first run comes after `everyMs`: opening loads by itself.
 *
 * `wanted` says whether the answer is still of use; `returned` that the app has just come back;
 * `signal` ends the requests of a run that took too long, before the next one starts.
 */
export function useForegroundRefresh({
  active,
  everyMs,
  refresh,
}: {
  active: boolean
  everyMs: number
  refresh: (wanted: () => boolean, returned: boolean, signal: AbortSignal) => Promise<RefreshResult>
}) {
  const latest = useRef(refresh)
  useEffect(() => {
    latest.current = refresh
  }, [refresh])

  useEffect(() => {
    if (!active) return
    let ended = false
    let running = false
    let again = false
    let failures = 0
    let startedAt = Date.now()
    let timer = 0
    let requests = new AbortController()
    const wanted = () => !ended && canAsk()
    const plan = () => {
      window.clearTimeout(timer)
      if (!wanted()) return
      const wait = Math.min(everyMs * 2 ** failures, LONGEST_WAIT_MS)
      timer = window.setTimeout(() => void run(false), wait)
    }
    const run = async (returned: boolean) => {
      window.clearTimeout(timer)
      running = true
      startedAt = Date.now()
      let over = false
      let giveUp = 0
      requests = new AbortController()
      const result = await Promise.race([
        latest.current(() => !over && wanted(), returned, requests.signal),
        new Promise<RefreshResult>((resolve) => {
          giveUp = window.setTimeout(() => resolve("failed"), GIVE_UP_MS)
        }),
      ])
      window.clearTimeout(giveUp)
      over = true
      requests.abort()
      running = false
      if (result === "refused") ended = true
      failures = result === "failed" ? failures + 1 : 0
      if (again && wanted()) void run(true)
      else plan()
      again = false
    }
    const onChange = () => {
      if (!wanted()) window.clearTimeout(timer)
      else if (Date.now() - startedAt < TOGETHER_MS) {
        if (!running) plan()
      } else if (running) again = true
      else void run(true)
    }
    plan()
    document.addEventListener("visibilitychange", onChange)
    for (const type of ["focus", "online", "offline"]) window.addEventListener(type, onChange)
    return () => {
      ended = true
      requests.abort()
      window.clearTimeout(timer)
      document.removeEventListener("visibilitychange", onChange)
      for (const type of ["focus", "online", "offline"]) window.removeEventListener(type, onChange)
    }
  }, [active, everyMs])
}
