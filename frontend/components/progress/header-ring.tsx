"use client"

import { useEffect, useState } from "react"
import { readSeen, writeSeen } from "@/lib/progress/last-seen"
import { useFillFrom } from "@/lib/progress/motion"
import { useProgress } from "@/lib/progress/progress-context"
import { faceFor, initialOf, ringLabel, ringProgress } from "@/lib/progress/view-model"
import { cn } from "@/lib/utils"
import { AvatarRing } from "./avatar-ring"
import styles from "./header-ring.module.css"

/**
 * The avatar ring on a main tab's header: this week's done / counted, and the way into Profile.
 * Renders nothing unless Progress is on for the household, so tabs look exactly as before.
 * "corner" sits 20px from the right edge, level with the eyebrow; "inline" sits in a header row.
 */
export function HeaderProgressRing({
  placement = "corner",
  className,
}: {
  placement?: "corner" | "inline"
  className?: string
}) {
  const progress = useProgress()
  if (!progress.enabled || !progress.me) return null
  return <EnabledRing className={className} placement={placement} />
}

function EnabledRing({
  placement,
  className,
}: {
  placement: "corner" | "inline"
  className?: string
}) {
  const { me, viewerId, viewerName, householdId, colorFor, openProfile } = useProgress()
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
      className={cn(styles.button, styles[placement], className)}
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
      />
    </button>
  )
}
