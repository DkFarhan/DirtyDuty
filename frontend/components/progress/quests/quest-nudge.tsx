"use client"

import { ChevronRight } from "lucide-react"
import { useEffect, useState } from "react"
import { useChoreSync } from "@/lib/chore-sync/store"
import { progressApi, type ProgressMe, type Quest } from "@/lib/progress/api"
import { useProgress } from "@/lib/progress/progress-context"
import {
  currentQuests,
  nudgeCopy,
  questIcon,
  requestQuestsScroll,
  type LoadedQuests,
} from "@/lib/progress/quests"
import { cn } from "@/lib/utils"
import styles from "./quest-nudge.module.css"

/**
 * Home's quest nudge (Figma 511:236; light 515:684): the active quest closest to done, under "Your
 * week". Tapping opens Progress at the Quests card.
 */
export function QuestNudge({
  quest,
  theme,
  onOpen,
}: {
  quest: Quest
  theme: "light" | "dark"
  onOpen: () => void
}) {
  const copy = nudgeCopy(quest)
  const Icon = questIcon(quest.icon)
  return (
    <button
      className={cn(styles.nudge, theme === "dark" ? styles.dark : styles.light)}
      data-testid="quest-nudge"
      onClick={onOpen}
      type="button"
    >
      <span aria-hidden="true" className={styles.tile}>
        <Icon size={20} strokeWidth={1.75} />
      </span>
      <span className={styles.text}>
        <span className={styles.eyebrow}>{copy.eyebrow}</span>
        <strong className={styles.title}>{copy.title}</strong>
        <span className={styles.line}>{copy.line}</span>
      </span>
      <ChevronRight aria-hidden="true" className={styles.chevron} size={18} strokeWidth={2} />
    </button>
  )
}

/** The nudge as Home shows it: only while Progress is on and a quest is active. */
export function QuestNudgeSlot({ theme }: { theme: "light" | "dark" }) {
  const { enabled, me, dataRevision, householdId } = useProgress()
  if (!enabled || !me || !householdId) return null
  return (
    <ConnectedNudge householdId={householdId} me={me} dataRevision={dataRevision} theme={theme} />
  )
}

function ConnectedNudge({
  householdId,
  me,
  dataRevision,
  theme,
}: {
  householdId: string
  me: ProgressMe
  dataRevision: number
  theme: "light" | "dark"
}) {
  const { navigate } = useChoreSync()
  // Kept with its household and week: a response from before the weekly close never shows.
  const [loaded, setLoaded] = useState<LoadedQuests | null>(null)

  // Read on opening Home, then again after every completion and focus.
  useEffect(() => {
    let live = true
    progressApi
      .quests(householdId)
      .then((quests) => {
        if (live) setLoaded({ householdId, data: quests })
      })
      .catch(() => {
        // A bonus on Home: the next refresh tries again.
      })
    return () => {
      live = false
    }
  }, [householdId, dataRevision])

  const quest = currentQuests(loaded, householdId, me.thisWeek.weekStart)?.nudge ?? null
  if (!quest) return null
  return (
    <QuestNudge
      onOpen={() => {
        requestQuestsScroll()
        navigate("progress")
      }}
      quest={quest}
      theme={theme}
    />
  )
}
