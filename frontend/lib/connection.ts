"use client"

import { useEffect, useRef } from "react"
import { CONNECTION_ERROR } from "./connection-message"

/**
 * Takes {@link message} away when the connection is back, if it says that there was none. Nothing is
 * sent again: what was typed stays, and the person taps Save once more.
 */
export function useClearOnReconnect(message: string | null | undefined, clear: () => void) {
  const latest = useRef(clear)
  useEffect(() => {
    latest.current = clear
  })
  const disconnected = message === CONNECTION_ERROR
  useEffect(() => {
    if (!disconnected) return
    const onReturn = () => {
      if (navigator.onLine && document.visibilityState === "visible") latest.current()
    }
    window.addEventListener("online", onReturn)
    document.addEventListener("visibilitychange", onReturn)
    return () => {
      window.removeEventListener("online", onReturn)
      document.removeEventListener("visibilitychange", onReturn)
    }
  }, [disconnected])
}
