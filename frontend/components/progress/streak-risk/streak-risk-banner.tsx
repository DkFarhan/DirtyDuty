"use client"

import { X } from "lucide-react"
import { useEffect, useState } from "react"
import { useChoreSync } from "@/lib/chore-sync/store"
import { progressApi } from "@/lib/progress/api"
import { orbForWeeks } from "@/lib/progress/orbs"
import { useProgress } from "@/lib/progress/progress-context"
import { riskBanner, riskCopy } from "@/lib/progress/stories"
import { cn } from "@/lib/utils"
import { Orb } from "../orb"
import styles from "./streak-risk-banner.module.css"

export type StreakRiskBannerProps = {
  theme: "light" | "dark"
  streak: number
  left: number
  /** Opens My Chores, where the unfinished chores are. */
  onOpen: () => void
  onDismiss: () => void
}

/**
 * Home's streak-at-risk banner (Figma 485:191): the current orb with a time-left ring that draws
 * once, the streak and what's left, a way to the chores and a dismiss. No push, no looping alarm.
 */
export function StreakRiskBanner({
  theme,
  streak,
  left,
  onOpen,
  onDismiss,
}: StreakRiskBannerProps) {
  const copy = riskCopy({ show: true, streak, left })
  const orb = orbForWeeks(streak).current?.orb ?? "spark"
  return (
    <section
      aria-label="Streak at risk"
      className={cn(styles.banner, theme === "dark" ? styles.dark : styles.light)}
      data-testid="streak-risk-banner"
    >
      <button className={styles.open} onClick={onOpen} type="button">
        <span aria-hidden="true" className={styles.art}>
          <svg className={styles.ring} viewBox="0 0 60 60">
            <circle className={styles.track} cx="30" cy="30" r="28" />
            <circle className={styles.left} cx="30" cy="30" pathLength="100" r="28" />
          </svg>
          <Orb label="" name={orb} size={44} />
        </span>
        <span className={styles.text}>
          <strong>{copy.title}</strong>
          <span>{copy.line}</span>
        </span>
      </button>
      <button
        aria-label="Dismiss for this week"
        className={styles.dismiss}
        onClick={onDismiss}
        type="button"
      >
        <X aria-hidden="true" size={14} strokeWidth={2.2} />
      </button>
    </section>
  )
}

/** The banner as Home shows it, while Progress is on here. */
export function StreakRiskSlot({ theme }: { theme: "light" | "dark" }) {
  const { enabled, me } = useProgress()
  // Off (or outside the app: previews and tests render Home on its own) there is nothing to show.
  if (!enabled || !me) return null
  return <ConnectedBanner theme={theme} />
}

/** From Progress's /me, rechecked every minute. */
function ConnectedBanner({ theme }: { theme: "light" | "dark" }) {
  const { me, householdId, refresh } = useProgress()
  const { navigate } = useChoreSync()
  const [now, setNow] = useState(() => Date.now())
  const [dismissed, setDismissed] = useState<string | null>(null)
  useEffect(() => {
    const timer = window.setInterval(() => setNow(Date.now()), 60_000)
    return () => window.clearInterval(timer)
  }, [])
  const banner = riskBanner(me, now)
  const week = me?.risk ? `${householdId}:${me.risk.weekStart}` : null
  if (!banner.show || dismissed === week) return null
  return (
    <StreakRiskBanner
      left={banner.left}
      onDismiss={() => {
        if (!householdId) return
        setDismissed(week)
        progressApi
          .dismissRisk(householdId)
          .then(refresh)
          .catch(() => {
            // Hidden for now; it may come back on the next load.
          })
      }}
      onOpen={() => navigate("my-chores")}
      streak={banner.streak}
      theme={theme}
    />
  )
}
