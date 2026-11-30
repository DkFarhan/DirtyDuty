"use client"

import { Award } from "lucide-react"
import { useCallback } from "react"
import type { ProgressMoment } from "@/lib/progress/api"
import { useProgressMoments } from "@/lib/progress/moments-context"
import { useProgress } from "@/lib/progress/progress-context"
import { faceFor, initialOf } from "@/lib/progress/view-model"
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
  const close = useCallback(() => dismiss(), [dismiss])
  const showOff = useCallback(() => dismiss("progress"), [dismiss])

  switch (moment.type) {
    case "ORB_UNLOCKED":
      return <OrbUnlock moment={moment} onClose={close} />
    case "MEDAL_UNLOCKED":
      // Phase 5 maps medal ids to their icons; until then a generic award.
      return (
        <MedalUnlock
          icon={Award}
          maxTier={moment.maxTier}
          name={moment.name}
          next={
            moment.next
              ? {
                  name: moment.next.name,
                  detail: moment.next.remaining,
                  icon: Award,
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
