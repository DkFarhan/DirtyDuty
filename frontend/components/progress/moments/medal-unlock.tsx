"use client"

import type { LucideIcon } from "lucide-react"
import { medalTierLabel } from "@/lib/progress/medals"
import { MedalArt } from "../medal-art"
import { UnlockScreen } from "./unlock-screen"

/**
 * A medal unlock (Phase 5 produces these; the screen is ready now). Everything it shows comes in
 * through these props.
 */
export type MedalUnlockProps = {
  name: string
  /** "You did 10 When-needed jobs for your housemates." */
  reason: string
  icon: LucideIcon
  tier: number
  maxTier: number
  /** Wins so far, for a one-tier award ("Won 2 times" instead of "Tier 1 of 1"). */
  count?: number
  /** The next tier; null at the top tier. */
  next: {
    name: string
    /** "15 more takeovers" */
    detail: string
    icon: LucideIcon
    current: number
    target: number
    /** Where the count was before this unlock; the bar fills from there. */
    previous: number
  } | null
  onClose: () => void
  inertSelector?: string
}

/** "NEW MEDAL": the orb unlock's template in gold, with a soft sunburst. */
export function MedalUnlock({
  name,
  reason,
  icon,
  tier,
  maxTier,
  count,
  next,
  onClose,
  inertSelector,
}: MedalUnlockProps) {
  return (
    <UnlockScreen
      chip={{ label: medalTierLabel({ tier, maxTier, count }) }}
      eyebrow="New medal"
      inertSelector={inertSelector}
      line={reason}
      next={
        next
          ? {
              art: <MedalArt icon={next.icon} locked size={44} />,
              name: next.name,
              detail: next.detail,
              current: next.current,
              target: next.target,
              previous: next.previous,
            }
          : null
      }
      onClose={onClose}
      reward={<MedalArt icon={icon} label={`${name} medal`} size={184} />}
      title={name}
      tone="gold"
    />
  )
}
