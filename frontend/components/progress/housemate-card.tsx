"use client"

import { Shield } from "lucide-react"
import { type CSSProperties, useId, useRef } from "react"
import { createPortal } from "react-dom"
import type { ProgressHousemate } from "@/lib/progress/api"
import {
  awardChipLabel,
  housemateStats,
  medalIcon,
  medalRow,
  titleTone,
} from "@/lib/progress/medals"
import { initialOf, ringProgress } from "@/lib/progress/view-model"
import { cn } from "@/lib/utils"
import { AvatarRing } from "./avatar-ring"
import { MedalArt } from "./medal-art"
import { useMomentDialog } from "./moments/use-moment-dialog"
import styles from "./housemate-card.module.css"
import { OVERLAY_TINTS } from "@/lib/progress/status-bar-tint"

export type HousemateCardProps = {
  theme: "light" | "dark"
  /** Shown while loading, so the sheet opens with the right name and colour straight away. */
  name: string
  face: readonly [string, string]
  housemate: ProgressHousemate | null
  state: "loading" | "error" | "ready"
  onClose: () => void
  onRetry: () => void
  /** Within the app the background is made inert; previews pass "" to skip that. */
  inertSelector?: string
}

/**
 * A housemate's public card (Figma 468:2 / 474:168): a bottom sheet over the blurred Progress
 * screen, glowing in their colour. No points history.
 */
export function HousemateCard({
  theme,
  name,
  face,
  housemate,
  state,
  onClose,
  onRetry,
  inertSelector,
}: HousemateCardProps) {
  const ref = useRef<HTMLDivElement>(null)
  const titleId = useId()
  useMomentDialog(ref, onClose, { inertSelector, tint: OVERLAY_TINTS.sheet })
  const shown = housemate?.displayName ?? name
  // Portalled to <body>, outside [data-app-root], so the screen behind goes inert. The layer is
  // fixed to the viewport, so it sits the same there.
  const sheet = (
    <div className={cn(styles.layer, theme === "dark" ? styles.dark : styles.light)}>
      {/* Pointer dismissal only: Close inside the dialog and Escape cover keyboards. */}
      <div aria-hidden="true" className={styles.backdrop} onClick={onClose} />
      <div
        aria-labelledby={titleId}
        aria-modal="true"
        className={styles.sheet}
        ref={ref}
        role="dialog"
        style={{ "--hm-glow": face[0] } as CSSProperties}
        tabIndex={-1}
      >
        <span aria-hidden="true" className={styles.glow} />
        <button aria-label="Close" className={styles.handle} onClick={onClose} type="button">
          <span aria-hidden="true" />
        </button>
        <div className={styles.avatar}>
          <AvatarRing
            colors={face}
            initial={initialOf(shown || "?")}
            label=""
            progress={
              housemate ? ringProgress(housemate.stats.weekCounted, housemate.stats.weekDone) : 0
            }
            size={92}
            tier={housemate?.rankTier ?? 0}
          />
        </div>
        <h2 className={styles.name} id={titleId}>
          {shown}
        </h2>
        {state === "ready" && housemate ? (
          <Body housemate={housemate} />
        ) : state === "error" ? (
          <div className={styles.message} role="alert">
            <p>We couldn’t load {shown}’s card.</p>
            <button className={styles.retry} onClick={onRetry} type="button">
              Try again
            </button>
          </div>
        ) : (
          <div aria-label="Loading" className={styles.loading} role="status">
            <span className={styles.shimmer} />
            <span className={cn(styles.shimmer, styles.shimmerTall)} />
          </div>
        )}
      </div>
    </div>
  )
  return typeof document === "undefined" ? sheet : createPortal(sheet, document.body)
}

function Body({ housemate }: { housemate: ProgressHousemate }) {
  const stats = housemateStats(housemate.stats)
  const medals = medalRow(housemate.medals)
  const tone = titleTone(housemate.title.kind)
  return (
    <>
      <p className={styles.meta}>
        <span className={cn(styles.titleChip, tone === "gold" && styles.titleGold)}>
          {housemate.title.name}
        </span>
        <span>
          Level {housemate.level}, {housemate.rank}
        </span>
      </p>
      <ul aria-label="Stats" className={styles.stats}>
        {stats.map((stat) => (
          <li key={stat.label}>
            <span className={styles.statValue}>{stat.value}</span>
            <span className={styles.statLabel}>{stat.label}</span>
            <span className={styles.statSub}>{stat.sub}</span>
          </li>
        ))}
      </ul>
      <section aria-labelledby="hm-medals" className={styles.block}>
        <div className={styles.blockHead}>
          <h3 id="hm-medals">Medals</h3>
          <span>{housemate.medals.length} earned</span>
        </div>
        {housemate.medals.length > 0 ? (
          <ul className={styles.medals}>
            {medals.shown.map((medal) => (
              <li key={medal.key}>
                <MedalArt icon={medalIcon(medal.key)} label={medal.name} size={46} />
              </li>
            ))}
            {medals.more > 0 && (
              <li aria-label={`${medals.more} more`} className={styles.more}>
                +{medals.more}
              </li>
            )}
          </ul>
        ) : (
          <p className={styles.empty}>No medals yet.</p>
        )}
      </section>
      {housemate.monthlyAwards.length > 0 && (
        <section aria-labelledby="hm-awards" className={styles.block}>
          <div className={styles.blockHead}>
            <h3 id="hm-awards">Monthly awards</h3>
          </div>
          <ul className={styles.awards}>
            {housemate.monthlyAwards.map((award) => {
              const Icon = medalIcon(award.key)
              return (
                <li className={styles.award} key={award.key}>
                  <Icon aria-hidden="true" size={14} strokeWidth={1.75} />
                  {awardChipLabel(award)}
                </li>
              )
            })}
          </ul>
        </section>
      )}
      <p className={styles.private}>
        <Shield aria-hidden="true" size={13} strokeWidth={1.75} />
        {housemate.displayName}’s points history stays private.
      </p>
    </>
  )
}
