"use client"

import { Check } from "lucide-react"
import { useMemo } from "react"
import { StaticThanksProvider } from "@/lib/progress/thanks-context"
import type { ThanksPerson, ThanksSummary, ThanksToday } from "@/lib/progress/thanks"
import { faceFor } from "@/lib/progress/view-model"
import { cn } from "@/lib/utils"
import { PREVIEW_VIEWER, previewColorFor } from "../progress-preview-fixtures"
import { StickerSheet } from "./sticker-sheet"
import { ThanksRow } from "./thanks-row"
import { ThanksTodayCard } from "./thanks-today-card"
import styles from "./thanks-preview.module.css"

/** The sticker sets, as the server sends them (backend StickerCatalog). */
export const PREVIEW_SETS = {
  bathroom: {
    name: "Bathroom set",
    chore: "Washroom",
    stickers: ["sparkling", "lifesaver", "squeaky_clean", "appreciated"],
  },
  kitchen: {
    name: "Kitchen set",
    chore: "Dishes",
    stickers: ["chefs_kiss", "spotless", "lifesaver", "appreciated"],
  },
  laundry: {
    name: "Laundry set",
    chore: "Laundry",
    stickers: ["fresh", "folded_to_perfection", "lifesaver", "appreciated"],
  },
  outdoor: {
    name: "Outdoor set",
    chore: "Shovel the driveway",
    stickers: ["hero_of_the_cold", "lifesaver", "strong_work", "appreciated"],
  },
  house: {
    name: "House set",
    chore: "Vacuum the hall",
    stickers: ["sparkling", "lifesaver", "strong_work", "appreciated"],
  },
} as const

export type PreviewSet = keyof typeof PREVIEW_SETS
export const previewSets = Object.keys(PREVIEW_SETS) as PreviewSet[]

const SAM: ThanksPerson = { userId: "user-sam", displayName: "Sam", avatarUrl: null }
const MAYA: ThanksPerson = { userId: "user-maya", displayName: "Maya", avatarUrl: null }
const ALEX: ThanksPerson = { userId: PREVIEW_VIEWER, displayName: "Alex", avatarUrl: null }

function summary(set: PreviewSet, overrides: Partial<ThanksSummary>): ThanksSummary {
  return {
    sourceType: "COMPLETION",
    sourceId: `preview-${set}`,
    recipient: SAM,
    count: 0,
    senders: [],
    topSticker: null,
    viewerThanked: false,
    viewerSticker: null,
    canThank: true,
    set,
    setName: PREVIEW_SETS[set].name,
    stickers: [...PREVIEW_SETS[set].stickers],
    ...overrides,
  }
}

const RECEIVED = summary("bathroom", {
  sourceId: "preview-received",
  recipient: ALEX,
  count: 2,
  senders: [SAM, MAYA],
  topSticker: { key: "sparkling", count: 2 },
  canThank: false,
})
const TO_THANK = summary("kitchen", { sourceId: "preview-to-thank" })
const THANKED = summary("laundry", {
  sourceId: "preview-thanked",
  recipient: MAYA,
  count: 1,
  senders: [ALEX],
  topSticker: { key: "folded_to_perfection", count: 1 },
  viewerThanked: true,
  viewerSticker: "folded_to_perfection",
  canThank: false,
})
const TODAY: ThanksToday = {
  count: 2,
  senders: [SAM, MAYA],
  sources: [{ sourceType: "COMPLETION", sourceId: "preview-received", title: "Washroom" }],
  stickers: ["sparkling", "appreciated"],
}

function DoneCard({
  title,
  detail,
  points,
  thanks,
}: {
  title: string
  detail: string
  points: number
  thanks: ThanksSummary
}) {
  return (
    <article className={styles.card}>
      <div className={styles.cardTop}>
        <span aria-hidden="true" className={styles.check}>
          <Check size={18} strokeWidth={2.4} />
        </span>
        <div className={styles.cardText}>
          <h3>{title}</h3>
          <p>{detail}</p>
        </div>
        <span className={styles.points}>+{points}</span>
      </div>
      <ThanksRow detail={`${title}, done today on time`} summary={thanks} />
    </article>
  )
}

/**
 * Dev-only (Progress phase 7): Home's "Done today" with the received card and row, a housemate's
 * card with the Thank button, the quiet Thanked state, and the sticker sheet for each set.
 */
export function ThanksPreview({
  theme,
  sheet,
}: {
  theme: "light" | "dark"
  /** Shows the sticker sheet for this set over the cards. */
  sheet: PreviewSet | null
}) {
  const value = useMemo(() => ({ viewerId: PREVIEW_VIEWER, today: TODAY }), [])
  const set = sheet ? PREVIEW_SETS[sheet] : null
  return (
    <StaticThanksProvider value={value}>
      <div className={cn(styles.page, sheet && styles.behindSheet)}>
        <p className={styles.eyebrow}>Done today</p>
        <ThanksTodayCard today={TODAY} />
        <DoneCard detail="Done today, on time" points={30} thanks={RECEIVED} title="Washroom" />
        <p className={styles.eyebrow}>Done by your housemates</p>
        <DoneCard detail="Sam · done today, on time" points={20} thanks={TO_THANK} title="Dishes" />
        <DoneCard
          detail="Maya · done today, on time"
          points={20}
          thanks={THANKED}
          title="Laundry"
        />
      </div>
      {set && sheet && (
        <StickerSheet
          detail={`${set.chore}, done today on time`}
          face={faceFor(previewColorFor(SAM.userId))}
          inertSelector=""
          inline
          onClose={() => undefined}
          onSelect={() => undefined}
          onSend={() => undefined}
          recipientName="Sam"
          selected={set.stickers[0]}
          setName={set.name}
          stickers={[...set.stickers]}
          theme={theme}
        />
      )}
    </StaticThanksProvider>
  )
}
