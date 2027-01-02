"use client"

import { useEffect, useRef, useState } from "react"

/** A phone says "online" before its connection carries anything: the waits before further tries. */
const AGAIN_AFTER_MS = [2_000, 5_000, 10_000]
/** With {@link useRetryOnReturn}'s `alone`: about this long between tries, not all tabs at once. */
const ALONE_AFTER_MS = 10_000

/**
 * While a load has {@link failed}, tries it again by itself when the browser is back online or the
 * app comes back into view, a few times if it keeps failing, and never while a try is still running.
 * With {@link alone} it also keeps trying every now and then while the app is in view, for a screen
 * that is stuck until it works.
 */
export function useRetryOnReturn(failed: boolean, retry: () => unknown, alone = false) {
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
    const wait =
      (ended && AGAIN_AFTER_MS[ended.tries - 1]) ||
      (alone ? ALONE_AFTER_MS * (1 + Math.random() / 2) : 0)
    const timer = wait ? window.setTimeout(() => run((ended?.tries ?? 0) + 1), wait) : 0
    const onReturn = () => run(1)
    window.addEventListener("online", onReturn)
    document.addEventListener("visibilitychange", onReturn)
    return () => {
      window.clearTimeout(timer)
      window.removeEventListener("online", onReturn)
      document.removeEventListener("visibilitychange", onReturn)
    }
  }, [alone, ended, failed])
}

/** The same for a load that an effect starts: a number for its dependencies, one higher each try. */
export function useAttemptOnReturn(failed: boolean) {
  const [attempt, setAttempt] = useState(0)
  useRetryOnReturn(failed, () => setAttempt((count) => count + 1))
  return attempt
}
