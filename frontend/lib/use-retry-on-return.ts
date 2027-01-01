"use client"

import { useEffect, useRef, useState } from "react"

/** A phone says "online" before its connection carries anything: the waits before further tries. */
const AGAIN_AFTER_MS = [2_000, 5_000, 10_000]

/**
 * While a load has {@link failed}, tries it again by itself when the browser is back online or the
 * app comes back into view, a few times if it keeps failing, and never while a try is still running.
 */
export function useRetryOnReturn(failed: boolean, retry: () => unknown) {
  const latest = useRef(retry)
  useEffect(() => {
    latest.current = retry
  }, [retry])
  const running = useRef(false)
  /** How many tries since the last return have ended; null before the first one. */
  const [ended, setEnded] = useState<{ tries: number } | null>(null)
  useEffect(() => {
    if (!failed) return
    const run = (tries: number) => {
      if (running.current || document.visibilityState !== "visible") return
      running.current = true
      window.clearTimeout(timer)
      void Promise.resolve(latest.current())
        .catch(() => undefined)
        .finally(() => {
          running.current = false
          setEnded({ tries })
        })
    }
    const wait = ended && AGAIN_AFTER_MS[ended.tries - 1]
    const timer = wait ? window.setTimeout(() => run(ended.tries + 1), wait) : 0
    const onReturn = () => run(1)
    window.addEventListener("online", onReturn)
    document.addEventListener("visibilitychange", onReturn)
    return () => {
      window.clearTimeout(timer)
      window.removeEventListener("online", onReturn)
      document.removeEventListener("visibilitychange", onReturn)
    }
  }, [ended, failed])
}

/** The same for a load that an effect starts: a number for its dependencies, one higher each try. */
export function useAttemptOnReturn(failed: boolean) {
  const [attempt, setAttempt] = useState(0)
  useRetryOnReturn(failed, () => setAttempt((count) => count + 1))
  return attempt
}
