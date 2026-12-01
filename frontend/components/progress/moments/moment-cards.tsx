"use client"

import { type CSSProperties, type ReactNode, useEffect, useId, useRef, useState } from "react"
import type { LevelMoment, RankTier } from "@/lib/progress/api"
import { levelUpLine, rankIndex, RANKS, rankUpLine } from "@/lib/progress/moments"
import { haptic, useReducedMotion } from "@/lib/progress/motion"
import { cn } from "@/lib/utils"
import { AvatarRing } from "../avatar-ring"
import { ShinyButton } from "../shiny-button"
import { Confetti } from "./confetti"
import styles from "./moment-cards.module.css"
import { useMomentDialog } from "./use-moment-dialog"
import { OVERLAY_TINTS } from "@/lib/progress/status-bar-tint"

/** The dial sweeps 0→100% from 300ms over 900ms; the number rolls when it finishes. */
const DIAL_DONE_MS = 1200

type CardShellProps = {
  tone: "mint" | "gold"
  titleId: string
  onClose: () => void
  inertSelector?: string
  children: ReactNode
}

/** A card over the blurred current screen. The backdrop dismisses it, as do Escape and the button. */
function CardShell({ tone, titleId, onClose, inertSelector, children }: CardShellProps) {
  const ref = useRef<HTMLDivElement>(null)
  useMomentDialog(ref, onClose, { inertSelector, tint: OVERLAY_TINTS.card })
  return (
    <div className={styles.layer} data-pg-moment="">
      {/* Presentational: tapping it dismisses, but Close, Nice and Not now inside the dialog are
          the accessible controls. */}
      <div aria-hidden="true" className={styles.backdrop} data-pg-motion="" onClick={onClose} />
      <div
        aria-labelledby={titleId}
        aria-modal="true"
        className={cn(styles.card, styles[tone])}
        data-pg-moment=""
        data-pg-motion=""
        ref={ref}
        role="dialog"
        tabIndex={-1}
      >
        {children}
      </div>
    </div>
  )
}

export type LevelUpCardProps = {
  moment: LevelMoment
  onClose: () => void
  inertSelector?: string
}

/** Level-up: the dial fills, the number rolls to the new level, confetti once. */
export function LevelUpCard({ moment, onClose, inertSelector }: LevelUpCardProps) {
  const titleId = useId()
  const reduced = useReducedMotion()
  const [rolled, setRolled] = useState(false)
  const shownLevel = reduced || rolled ? moment.toLevel : moment.fromLevel

  useEffect(() => {
    haptic("success")
    if (reduced) return
    const timer = window.setTimeout(() => setRolled(true), DIAL_DONE_MS)
    return () => window.clearTimeout(timer)
  }, [reduced])

  const current = rankIndex(moment.rank)
  const gained = moment.toLevel - moment.fromLevel

  return (
    <CardShell inertSelector={inertSelector} onClose={onClose} titleId={titleId} tone="mint">
      <Confetti originY="22%" />
      <div aria-hidden="true" className={styles.dial}>
        <span className={styles.bloom} />
        <span className={styles.ticks} />
        <span className={styles.track} />
        <span className={styles.sweep} data-pg-motion="" />
        <span className={styles.face}>
          <span className={styles.dialLabel}>Level</span>
          <span
            className={cn(styles.dialNumber, rolled && !reduced && styles.rolled)}
            data-pg-motion=""
            key={shownLevel}
          >
            {shownLevel}
          </span>
        </span>
        {gained > 0 && <span className={styles.upTag}>+{gained}</span>}
      </div>

      <h2 className={styles.heading} id={titleId}>
        Level up
      </h2>
      <p className="sr-only">Level {moment.toLevel}.</p>
      <p className={styles.line}>{levelUpLine(moment)}</p>

      <div className={cn(styles.panel, styles.stats)} data-pg-motion="">
        <div className={styles.statRow}>
          <div className={styles.stat}>
            <span className={styles.statValue}>+{moment.pointsThisWeek}</span>
            <span className={styles.statLabel}>points this week</span>
          </div>
          <span aria-hidden="true" className={styles.statDivider} />
          <div className={styles.stat}>
            {moment.pointsToNext === null ? (
              <>
                <span className={styles.statValue}>Max</span>
                <span className={styles.statLabel}>top level</span>
              </>
            ) : (
              <>
                <span className={styles.statValue}>{moment.pointsToNext}</span>
                <span className={styles.statLabel}>to Level {moment.toLevel + 1}</span>
              </>
            )}
          </div>
        </div>
        <span aria-hidden="true" className={styles.hairline} />
        <div className={styles.path}>
          <span aria-hidden="true" className={styles.pips}>
            {RANKS.map((rank, index) => {
              const position = index + 1
              const state =
                position < current
                  ? "done"
                  : position === current
                    ? "current"
                    : position === current + 1
                      ? "next"
                      : "ahead"
              return <span className={cn(styles.pip, styles[state])} key={rank.name} />
            })}
          </span>
          <span className={styles.pathLabels}>
            <span className={styles.pathCurrent}>
              Rank {current} of 10, {moment.rank}
            </span>
            {moment.nextRank && (
              <span>
                {moment.nextRank.name} at {moment.nextRank.level}
              </span>
            )}
          </span>
        </div>
      </div>

      <ShinyButton className={styles.primary} fullWidth onClick={onClose} tone="mint">
        Nice
      </ShinyButton>
    </CardShell>
  )
}

export type RankUpCardProps = {
  moment: LevelMoment
  /** The viewer's initial and face colours for the avatar. */
  initial: string
  colors: readonly [string, string]
  onClose: () => void
  /** "Show it off": closes, then opens the Progress tab. */
  onShowOff: () => void
  inertSelector?: string
}

const TIER_RING: Record<RankTier, string> = {
  0: "conic-gradient(#76e9de, #9ff5ec, #1aadb0, #76e9de)",
  1: "conic-gradient(#f3dda4, #76e9de, #e9c77b, #9ff5ec, #f3dda4)",
  2: "conic-gradient(#fff1cc, #e9c77b, #76e9de, #f3dda4, #9ff5ec, #fff1cc)",
  3: "conic-gradient(#fff1cc, #e9c77b, #76e9de, #c99a4a, #f3dda4, #9ff5ec, #fff1cc)",
}

/** Rank-up: rarer and gold, with the new avatar ring. */
export function RankUpCard({
  moment,
  initial,
  colors,
  onClose,
  onShowOff,
  inertSelector,
}: RankUpCardProps) {
  const titleId = useId()
  const tierChanged = moment.ringTier !== moment.previousRingTier

  useEffect(() => {
    haptic("strong")
  }, [])

  const showPanel = tierChanged || moment.nextRank !== null

  return (
    <CardShell inertSelector={inertSelector} onClose={onClose} titleId={titleId} tone="gold">
      <Confetti originY="20%" />
      <div aria-hidden="true" className={styles.hero}>
        <span className={styles.sunburst} data-pg-motion="" />
        <span className={styles.mintBloom} />
        <span className={styles.goldTicks} />
        <span className={styles.goldHairline} />
        <span
          className={styles.avatar}
          data-pg-motion=""
          data-tier={moment.ringTier}
          style={
            {
              "--face-a": colors[0],
              "--face-b": colors[1],
              "--rank-ring": TIER_RING[moment.ringTier],
            } as CSSProperties
          }
        >
          <span className={styles.avatarRing} data-pg-motion="" />
          <span className={styles.avatarFace}>{initial}</span>
        </span>
        <span className={styles.rankChip}>Rank {rankIndex(moment.rank)} of 10</span>
      </div>

      <h2 className={cn(styles.rankName, styles.nameRise)} data-pg-motion="" id={titleId}>
        {moment.rank}
      </h2>
      <p className={styles.line}>{rankUpLine(moment)}</p>

      {showPanel && (
        <div className={cn(styles.panel, styles.stats)} data-pg-motion="">
          {tierChanged && (
            <>
              <div className={styles.beforeAfter}>
                <span className={cn(styles.mini, styles.miniBefore)}>
                  <AvatarRing
                    colors={colors}
                    initial={initial}
                    label=""
                    progress={1}
                    ring={moment.previousRingTier > 0 ? "rank" : "weekly"}
                    size={44}
                    tier={moment.previousRingTier}
                  />
                  <span>{moment.previousRank}</span>
                </span>
                <span aria-hidden="true" className={styles.arrow} />
                <span className={cn(styles.mini, styles.miniAfter)}>
                  <AvatarRing
                    colors={colors}
                    initial={initial}
                    label=""
                    progress={1}
                    ring="rank"
                    size={44}
                    tier={moment.ringTier}
                  />
                  <span>{moment.rank}</span>
                </span>
              </div>
              {moment.nextRank && <span aria-hidden="true" className={styles.hairline} />}
            </>
          )}
          {moment.nextRank && (
            <p className={styles.nextRank}>
              <span>Next rank</span>
              <span className={styles.nextRankValue}>
                {moment.nextRank.name} at Level {moment.nextRank.level}
              </span>
            </p>
          )}
        </div>
      )}

      <ShinyButton
        className={cn(styles.primary, styles.shine)}
        fullWidth
        onClick={onShowOff}
        tone="gold"
      >
        Show it off
      </ShinyButton>
      <button className={styles.secondary} onClick={onClose} type="button">
        Not now
      </button>
    </CardShell>
  )
}
