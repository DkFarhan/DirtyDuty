"use client"

import { useEffect, useRef } from "react"

/**
 * While a load has {@link failed}, tries it again by itself when the browser is back online or the
 * app comes back into view: once each time, and never while a try is still running.
 */
export function useRetryOnReturn(failed: boolean, retry: () => Promise<unknown>) {
  const latest = useRef(retry)
  useEffect(() => {
    latest.current = retry
  }, [retry])
  const running = useRef(false)
  useEffect(() => {
    if (!failed) return
    const onReturn = () => {
      if (running.current || document.visibilityState !== "visible") return
      running.current = true
      void latest.current().finally(() => (running.current = false))
    }
    window.addEventListener("online", onReturn)
    document.addEventListener("visibilitychange", onReturn)
    return () => {
      window.removeEventListener("online", onReturn)
      document.removeEventListener("visibilitychange", onReturn)
    }
  }, [failed])
}
