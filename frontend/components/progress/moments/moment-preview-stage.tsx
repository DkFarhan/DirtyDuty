"use client"

import { Check } from "lucide-react"
import { useEffect, useRef, useState } from "react"
import type { CompletionFloat as FloatState } from "@/lib/progress/moments-context"
import { RING_PULSE_DELAY_MS } from "@/lib/progress/moments-context"
import { CompletionFloat } from "./completion-float"
import { MedalUnlock } from "./medal-unlock"
import { LevelUpCard, RankUpCard } from "./moment-cards"
import styles from "./moment-preview-stage.module.css"
import {
  LEVEL_PREVIEW,
  MEDAL_AWARD_PREVIEW,
  MEDAL_PREVIEW,
  MYTHIC_PREVIEW,
  ORB_ETERNAL_PREVIEW,
  ORB_PREVIEW,
  RANK_SAME_PREVIEW,
  RANK_TIER_PREVIEW,
  type MomentPreview,
} from "./moment-preview-fixtures"
import { OrbUnlock } from "./orb-unlock"

/**
 * Dev preview only: one moment over whatever is on screen. Closing hides it until the next
 * replay. The app's background isn't made inert here (inertSelector="").
 */
export function MomentPreviewStage({
  moment,
  initial,
  colors,
  onPulse,
}: {
  moment: MomentPreview
  initial: string
  colors: readonly [string, string]
  /** The float's ring pulse, for the screen's header ring. */
  onPulse: () => void
}) {
  const [open, setOpen] = useState(true)
  const close = () => setOpen(false)
  if (!open || moment === "none") return null

  switch (moment) {
    case "float":
    case "float-late":
      return <FloatDemo late={moment === "float-late"} onPulse={onPulse} />
    case "orb":
      return <OrbUnlock inertSelector="" moment={ORB_PREVIEW} onClose={close} />
    case "orb-eternal":
      return <OrbUnlock inertSelector="" moment={ORB_ETERNAL_PREVIEW} onClose={close} />
    case "medal":
      return <MedalUnlock {...MEDAL_PREVIEW} inertSelector="" onClose={close} />
    case "medal-award":
      return <MedalUnlock {...MEDAL_AWARD_PREVIEW} inertSelector="" onClose={close} />
    case "level":
      return <LevelUpCard inertSelector="" moment={LEVEL_PREVIEW} onClose={close} />
    case "mythic":
      return <LevelUpCard inertSelector="" moment={MYTHIC_PREVIEW} onClose={close} />
    case "rank-tier":
    case "rank-same":
      return (
        <RankUpCard
          colors={colors}
          inertSelector=""
          initial={initial}
          moment={moment === "rank-tier" ? RANK_TIER_PREVIEW : RANK_SAME_PREVIEW}
          onClose={close}
          onShowOff={close}
        />
      )
  }
}

/** A stand-in "Mark complete" button; the float rises out of it to the header ring on load. */
function FloatDemo({ late, onPulse }: { late: boolean; onPulse: () => void }) {
  const button = useRef<HTMLButtonElement>(null)
  const [float, setFloat] = useState<FloatState | null>(null)
  const sequence = useRef(0)
  const pulse = useRef(onPulse)
  useEffect(() => {
    pulse.current = onPulse
  }, [onPulse])

  const fire = () => {
    const from = button.current?.getBoundingClientRect()
    const ring = document.querySelector("[data-progress-ring]")?.getBoundingClientRect()
    if (!from) return
    setFloat({
      id: ++sequence.current,
      points: late ? 15 : 30,
      late,
      from: { x: from.left + from.width / 2, y: from.top + from.height / 2 },
      to: ring ? { x: ring.left + ring.width / 2, y: ring.top + ring.height / 2 } : null,
    })
    if (!late) window.setTimeout(() => pulse.current(), RING_PULSE_DELAY_MS)
  }

  useEffect(() => {
    const timer = window.setTimeout(fire, 400)
    return () => window.clearTimeout(timer)
    // Once per mount; the preview's Replay remounts it.
  }, [])

  return (
    <>
      <div className={styles.demoCard}>
        <span className={styles.demoTitle}>Washroom</span>
        <span className={styles.demoMeta}>
          {late ? "Overdue · Mon, Oct 26" : "Today · 6:00 PM"}
        </span>
        <button className={styles.demoButton} onClick={fire} ref={button} type="button">
          <Check aria-hidden="true" size={16} strokeWidth={2.4} />
          Mark complete
        </button>
      </div>
      {float && <CompletionFloat float={float} key={float.id} onDone={() => setFloat(null)} />}
    </>
  )
}
