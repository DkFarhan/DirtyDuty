"use client"

import { Check } from "lucide-react"
import { useEffect, useRef, useState } from "react"
import { haptic } from "@/lib/progress/motion"
import { cn } from "@/lib/utils"
import styles from "./quest-toast.module.css"

/** How long the toast holds before lifting away. */
export const QUEST_TOAST_HOLD_MS = 2500
/** The drop-in and the lift-away (CSS has the same durations). */
const EXIT_MS = 320

/**
 * The quest-done toast (Figma 511:257; light 515:705): drops in from the top, holds about 2.5 s,
 * then lifts away and calls {@code onClose}. Tapping it calls {@code onOpen} instead. A light
 * success haptic, no confetti; reduced motion fades (CSS).
 */
export function QuestToast({
  title,
  reward,
  theme,
  onClose,
  onOpen,
  hold = QUEST_TOAST_HOLD_MS,
}: {
  title: string
  reward: number
  theme: "light" | "dark"
  onClose: () => void
  onOpen: () => void
  /** Previews pass Infinity to keep it on screen. */
  hold?: number
}) {
  const [leaving, setLeaving] = useState(false)
  const done = useRef(false)
  const close = useRef(onClose)
  useEffect(() => {
    close.current = onClose
  }, [onClose])

  useEffect(() => {
    haptic("success")
  }, [])

  useEffect(() => {
    if (!Number.isFinite(hold)) return
    const lift = window.setTimeout(() => setLeaving(true), hold)
    const end = window.setTimeout(() => {
      if (done.current) return
      done.current = true
      close.current()
    }, hold + EXIT_MS)
    return () => {
      window.clearTimeout(lift)
      window.clearTimeout(end)
    }
  }, [hold])

  return (
    <div className={cn(styles.anchor, theme === "dark" ? styles.dark : styles.light)}>
      <button
        aria-label={`Quest done: ${title}, plus ${reward} points. Open Progress.`}
        className={cn(styles.toast, leaving && styles.leaving)}
        data-pg-motion=""
        data-testid="quest-toast"
        onClick={() => {
          if (done.current) return
          done.current = true
          onOpen()
        }}
        type="button"
      >
        <span aria-hidden="true" className={styles.check}>
          <Check size={18} strokeWidth={2.6} />
        </span>
        <span className={styles.text}>
          <strong>Quest done</strong>
          <span>{title}</span>
        </span>
        <span className={styles.reward}>+{reward}</span>
      </button>
      <span aria-live="polite" className={styles.srOnly}>
        Quest done: {title}
      </span>
    </div>
  )
}
