"use client"

import { useEffect } from "react"
import { Check } from "lucide-react"
import { useJoinLink } from "@/lib/household/join-link-context"
import styles from "./welcome-toast.module.css"

const VISIBLE_MS = 4500

/** J5: shown on Home right after joining a household by link. */
export function WelcomeToast() {
  const { welcomeHouseholdName, dismissWelcome } = useJoinLink()

  useEffect(() => {
    if (!welcomeHouseholdName) return
    const timeout = window.setTimeout(dismissWelcome, VISIBLE_MS)
    return () => window.clearTimeout(timeout)
  }, [dismissWelcome, welcomeHouseholdName])

  if (!welcomeHouseholdName) return null
  return (
    <div aria-live="polite" className={styles.toast} role="status">
      <span aria-hidden="true" className={styles.check}>
        <Check size={15} strokeWidth={2.5} />
      </span>
      <p className={styles.message}>Welcome to {welcomeHouseholdName}.</p>
    </div>
  )
}
