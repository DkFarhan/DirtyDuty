"use client"

import { Shield, X } from "lucide-react"
import { type CSSProperties, type ReactNode, useEffect, useId, useRef } from "react"
import { haptic, useFillFrom, useReducedMotion } from "@/lib/progress/motion"
import { cn } from "@/lib/utils"
import { ShinyButton } from "../shiny-button"
import styles from "./unlock-screen.module.css"
import { useMomentDialog } from "./use-moment-dialog"
import { OVERLAY_TINTS } from "@/lib/progress/status-bar-tint"

export type UnlockNextUp = {
  /** The small locked reward (44px). */
  art: ReactNode
  name: string
  /** "4 more clean weeks" / "15 more takeovers". */
  detail: string
  current: number
  target: number
  /** Where the bar was before this unlock; it fills from there. */
  previous: number
}

export type UnlockScreenProps = {
  tone: "mint" | "gold"
  eyebrow: string
  title: string
  line: string
  /** The reward art (orb 208px or medal 184px). */
  reward: ReactNode
  /** "You also earned a shield" / "Tier 2 of 3"; omitted when there's nothing to say. */
  chip?: { label: string; icon?: "shield" } | null
  /** Hidden at the top of the ladder. */
  next?: UnlockNextUp | null
  onClose: () => void
  /** Within the app the background is made inert; previews pass "" to skip that. */
  inertSelector?: string
}

/**
 * The full-screen unlock template (streak orb, medal): reward, title, line, optional chip, a
 * Next-up panel and "Keep it going". Escape, the close button and the button all dismiss it.
 */
export function UnlockScreen({
  tone,
  eyebrow,
  title,
  line,
  reward,
  chip,
  next,
  onClose,
  inertSelector,
}: UnlockScreenProps) {
  const ref = useRef<HTMLDivElement>(null)
  const titleId = useId()
  const reduced = useReducedMotion()
  useMomentDialog(ref, onClose, { inertSelector, tint: OVERLAY_TINTS.canvas })

  useEffect(() => {
    haptic("success")
  }, [])

  const fill = next ? Math.min(1, next.current / Math.max(1, next.target)) : 0
  const previousFill = next ? Math.min(1, next.previous / Math.max(1, next.target)) : 0
  const shownFill = useFillFrom(fill, previousFill)

  return (
    <div
      aria-labelledby={titleId}
      aria-modal="true"
      className={cn(styles.screen, styles[tone])}
      data-pg-moment=""
      ref={ref}
      role="dialog"
      tabIndex={-1}
    >
      <span aria-hidden="true" className={styles.glow} />
      <span aria-hidden="true" className={cn(styles.halo, styles.haloInner)} />
      <span aria-hidden="true" className={cn(styles.halo, styles.haloMiddle)} />
      <span aria-hidden="true" className={cn(styles.halo, styles.haloOuter)} />

      <button aria-label="Close" className={styles.close} onClick={onClose} type="button">
        <X aria-hidden="true" size={18} strokeWidth={2} />
      </button>

      <div className={styles.content}>
        <p className={styles.eyebrow}>{eyebrow}</p>

        <div className={styles.stage}>
          {tone === "gold" && <span aria-hidden="true" className={styles.sunburst} />}
          {!reduced && (
            <>
              <span aria-hidden="true" className={cn(styles.ripple, styles.rippleOne)} />
              <span aria-hidden="true" className={cn(styles.ripple, styles.rippleTwo)} />
            </>
          )}
          <div className={styles.reward} data-pg-motion="">
            {reward}
          </div>
        </div>

        <h2 className={cn(styles.title, styles.rise)} data-pg-motion="" id={titleId}>
          {title}
        </h2>
        <p className={cn(styles.line, styles.rise)} data-pg-motion="">
          {line}
        </p>
        {chip ? (
          <p className={cn(styles.chip, styles.rise, styles.second)} data-pg-motion="">
            {chip.icon === "shield" && <Shield aria-hidden="true" size={15} strokeWidth={2} />}
            {chip.label}
          </p>
        ) : (
          <span aria-hidden="true" className={styles.chipSpace} />
        )}

        {next && (
          <div className={cn(styles.next, styles.rise, styles.third)} data-pg-motion="">
            <div aria-hidden="true" className={styles.nextArt}>
              {next.art}
            </div>
            <div className={styles.nextText}>
              <span className={styles.nextLabel}>Next up</span>
              <span className={styles.nextName}>{next.name}</span>
              <span className={styles.nextDetail}>{next.detail}</span>
              <span aria-hidden="true" className={styles.bar}>
                <span className={styles.barFill} style={{ "--fill": shownFill } as CSSProperties} />
              </span>
            </div>
            <span className={styles.count}>
              <span className="sr-only">
                {next.current} of {next.target}
              </span>
              <span aria-hidden="true">
                {next.current} / {next.target}
              </span>
            </span>
          </div>
        )}

        <div className={styles.actions}>
          <ShinyButton fullWidth onClick={onClose} tone={tone}>
            Keep it going
          </ShinyButton>
        </div>
      </div>
    </div>
  )
}
