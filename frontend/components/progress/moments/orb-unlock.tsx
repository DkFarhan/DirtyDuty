"use client"

import type { OrbUnlockedMoment } from "@/lib/progress/api"
import { ORB_PALETTES } from "@/lib/progress/orbs"
import { Orb } from "../orb"
import { UnlockScreen } from "./unlock-screen"

export type OrbUnlockProps = {
  moment: Pick<OrbUnlockedMoment, "orb" | "weeks" | "shieldEarned" | "nextOrb" | "weeksToNextOrb">
  onClose: () => void
  inertSelector?: string
}

/** "NEW STREAK ORB": the orb a ladder week unlocked, and the next one to reach. */
export function OrbUnlock({ moment, onClose, inertSelector }: OrbUnlockProps) {
  const name = ORB_PALETTES[moment.orb].label
  const target =
    moment.nextOrb && moment.weeksToNextOrb !== null ? moment.weeks + moment.weeksToNextOrb : null
  return (
    <UnlockScreen
      chip={moment.shieldEarned ? { label: "You also earned a shield", icon: "shield" } : null}
      eyebrow="New streak orb"
      inertSelector={inertSelector}
      line={`${moment.weeks} clean ${moment.weeks === 1 ? "week" : "weeks"} in a row. Nothing slipped.`}
      next={
        moment.nextOrb && target !== null && moment.weeksToNextOrb !== null
          ? {
              art: <Orb label="" name={moment.nextOrb} size={44} state="locked" />,
              name: ORB_PALETTES[moment.nextOrb].label,
              detail: `${moment.weeksToNextOrb} more clean ${moment.weeksToNextOrb === 1 ? "week" : "weeks"}`,
              current: moment.weeks,
              target,
              previous: Math.max(0, moment.weeks - 1),
            }
          : null
      }
      onClose={onClose}
      reward={<Orb label={`${name} orb`} name={moment.orb} size={208} state="earned" />}
      title={name}
      tone="mint"
    />
  )
}
