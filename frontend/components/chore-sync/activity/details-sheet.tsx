"use client"

import { ArrowRight } from "lucide-react"
import type { ActivityRow } from "@/lib/activity/api"
import { detailsOf } from "@/lib/activity/details"
import type { HistoryChore } from "@/lib/chore-sync/store"
import { categoryTint } from "../category-icon"
import { BottomSheet, type ResolvedTheme } from "../page-parts"
import shared from "../page-parts.module.css"
import styles from "./activity.module.css"

/** Everything known about one row (Figma D1–D7). */
export function DetailsSheet({
  row,
  timeZone,
  theme,
  onClose,
  onOpenHistory,
}: {
  row: ActivityRow
  timeZone: string
  theme: ResolvedTheme
  onClose: () => void
  /** Absent where the chore's history is already what's open. */
  onOpenHistory?: (chore: HistoryChore) => void
}) {
  const { eyebrow, title, icon, moved, changes, facts, note, chore } = detailsOf(row, timeZone)
  return (
    <BottomSheet eyebrow={eyebrow.toUpperCase()} onClose={onClose} theme={theme} title={title}>
      {moved && (
        <div className={`${styles.moved} ${categoryTint}`} data-category={icon}>
          <div>
            <span>Before</span>
            <strong>{moved.from.day}</strong>
            {moved.from.time}
          </div>
          <ArrowRight aria-hidden="true" size={18} strokeWidth={2.4} />
          <div>
            <span>After</span>
            <strong>{moved.to.day}</strong>
            {moved.to.time}
          </div>
        </div>
      )}
      {changes.length > 0 && (
        <dl className={`${styles.changes} ${categoryTint}`} data-category={icon}>
          {changes.map(({ label, from, to, text }, index) => (
            <div key={index}>
              <dt>{label}</dt>
              {text === undefined ? (
                <dd className={styles.changed}>
                  <span>{from}</span>
                  <span>
                    <ArrowRight aria-hidden="true" size={13} strokeWidth={2.8} />
                    <span className="sr-only"> to </span>
                    <span>{to}</span>
                  </span>
                </dd>
              ) : (
                text && <dd>{text}</dd>
              )}
            </div>
          ))}
        </dl>
      )}
      <dl className={styles.facts}>
        {facts.map(({ label, value }) => (
          <div key={label}>
            <dt>{label}</dt>
            <dd>{value}</dd>
          </div>
        ))}
      </dl>
      {note && <p className={styles.note}>{note}</p>}
      {chore && onOpenHistory && (
        <button
          className={`${shared.primary} ${styles.apply}`}
          onClick={() => onOpenHistory(chore)}
          type="button"
        >
          See this chore’s history
        </button>
      )}
    </BottomSheet>
  )
}
