"use client"

import { useCallback } from "react"
import type { ProgressMoment } from "@/lib/progress/api"
import { medalIcon } from "@/lib/progress/medals"
import { useProgressMoments } from "@/lib/progress/moments-context"
import { useProgress } from "@/lib/progress/progress-context"
import { requestQuestsScroll } from "@/lib/progress/quests"
import { faceFor, initialOf } from "@/lib/progress/view-model"
import { QuestToast } from "../quests/quest-toast"
import { CompletionFloatLayer } from "./completion-float"
import { MedalUnlock } from "./medal-unlock"
import { LevelUpCard, RankUpCard } from "./moment-cards"
import { OrbUnlock } from "./orb-unlock"

/** Mounted once in the app shell: the completion float and the current moment, if any. */
export function ProgressMomentLayer() {
  const { enabled, current, dismiss } = useProgressMoments()
  if (!enabled) return null
  return (
    <>
      <CompletionFloatLayer />
      {current && <MomentView dismiss={dismiss} moment={current} />}
    </>
  )
}

function MomentView({
  moment,
  dismiss,
}: {
  moment: ProgressMoment
  dismiss: (then?: "progress") => void
}) {
  const { viewerId, viewerName, colorFor } = useProgress()
  // The app's resolved theme is the html.dark class (no provider needed in previews and tests).
  const theme =
    typeof document !== "undefined" && document.documentElement.classList.contains("dark")
      ? "dark"
      : "light"
  const close = useCallback(() => dismiss(), [dismiss])
  const showOff = useCallback(() => dismiss("progress"), [dismiss])

  switch (moment.type) {
    case "QUEST_DONE":
      return (
        <QuestToast
          key={moment.key}
          onClose={close}
          onOpen={() => {
            requestQuestsScroll()
            showOff()
          }}
          reward={moment.reward}
          theme={theme}
          title={moment.title}
        />
      )
    case "ORB_UNLOCKED":
      return <OrbUnlock moment={moment} onClose={close} />
    case "MEDAL_UNLOCKED":
      return (
        <MedalUnlock
          count={moment.count}
          icon={medalIcon(moment.medal)}
          maxTier={moment.maxTier}
          name={moment.name}
          next={
            moment.next
              ? {
                  name: moment.next.name,
                  detail: moment.next.remaining,
                  icon: medalIcon(moment.medal),
                  current: moment.next.current,
                  target: moment.next.target,
                  previous: Math.max(0, moment.next.current - 1),
                }
              : null
          }
          onClose={close}
          reason={moment.reason}
          tier={moment.tier}
        />
      )
    case "LEVEL_UP":
      return <LevelUpCard moment={moment} onClose={close} />
    case "RANK_UP":
      return (
        <RankUpCard
          colors={faceFor(viewerId ? colorFor(viewerId) : null)}
          initial={initialOf(viewerName || "?")}
          moment={moment}
          onClose={close}
          onShowOff={showOff}
        />
      )
  }
}
