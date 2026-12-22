"use client"

import { useEffect } from "react"
import type { CardFeedback } from "./card-feedback"

/**
 * An error under a card ("I did it" failed while offline) goes away when the device is back
 * online (F58): it described the lost connection, and leaving it up reads as still failing. The
 * screen's data refresh brings the chore's real state.
 */
export function useClearErrorOnReconnect(
  feedback: CardFeedback | null,
  setFeedback: (update: (current: CardFeedback | null) => CardFeedback | null) => void,
) {
  const hasError = feedback?.tone === "error"
  useEffect(() => {
    if (!hasError) return
    const onOnline = () => setFeedback((current) => (current?.tone === "error" ? null : current))
    window.addEventListener("online", onOnline)
    return () => window.removeEventListener("online", onOnline)
  }, [hasError, setFeedback])
}
