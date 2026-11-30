"use client"

import { useEffect, useState } from "react"
import { readSeen, writeSeen } from "@/lib/progress/last-seen"
import { useProgressMoments } from "@/lib/progress/moments-context"
import { useFillFrom } from "@/lib/progress/motion"
import { useProgress } from "@/lib/progress/progress-context"
import { faceFor, initialOf, ringLabel, ringProgress } from "@/lib/progress/view-model"
import { cn } from "@/lib/utils"
import { AvatarRing } from "./avatar-ring"
import styles from "./header-ring.module.css"

/**
 * The avatar ring on a main tab's header: this week's done / counted, and the way into Profile.
 * Renders nothing unless Progress is on for the household, so tabs look exactly as before. It
 * sits 20px from the right screen edge, on the tab line (level with the eyebrow), on every tab.
 */
export function HeaderProgressRing({ className }: { className?: string }) {
  const progress = useProgress()
  if (!progress.enabled || !progress.me) return null
  return <EnabledRing className={className} />
}

function EnabledRing({ className }: { className?: string }) {
  const { me, viewerId, viewerName, householdId, colorFor, openProfile } = useProgress()
  // Bumps on an on-time completion: the ring pulses once (pg-pulse) as the "+N" arrives.
  const { pulseTick } = useProgressMoments()
  // Only ticks that arrive while this ring is mounted pulse; an earlier completion doesn't replay.
  const [mountedTick] = useState(pulseTick)
  const counted = me?.thisWeek.counted ?? 0
  const done = me?.thisWeek.done ?? 0
  const target = ringProgress(counted, done)
  const [seen] = useState(() => readSeen(viewerId, householdId).ring ?? 0)
  const shown = useFillFrom(target, seen)

  useEffect(() => {
    writeSeen(viewerId, householdId, { ring: target })
  }, [householdId, target, viewerId])

  return (
    <button
      aria-label={ringLabel(counted, done)}
      className={cn(styles.button, styles.corner, className)}
      data-progress-ring=""
      onClick={openProfile}
      type="button"
    >
      <AvatarRing
        colors={faceFor(viewerId ? colorFor(viewerId) : null)}
        initial={initialOf(viewerName || "?")}
        label=""
        progress={shown}
        size={48}
        tier={me?.rankTier ?? 0}
      />
      {pulseTick > mountedTick && (
        <span aria-hidden="true" className={styles.pulse} data-pg-motion="" key={pulseTick} />
      )}
    </button>
  )
}
