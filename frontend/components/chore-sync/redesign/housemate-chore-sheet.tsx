"use client"

import { useId, useRef } from "react"
import { createPortal } from "react-dom"
import {
  Bell,
  BellRing,
  Check,
  CircleAlert,
  Clock,
  History,
  ListChecks,
  UserRound,
} from "lucide-react"
import { useProgressEnabled } from "@/lib/progress/progress-context"
import { ThanksRow } from "@/components/progress/thanks/thanks-row"
import { useDialogFocus } from "../use-dialog-focus"
import { useBackCloses } from "../use-back-closes"
import { AvatarCluster } from "./avatar-cluster"
import type { HousemateSheetView } from "./home-today"
import type { HomeVisualTheme } from "./home-screen-view"
import styles from "./housemate-chore-sheet.module.css"

/**
 * Someone else's chore or a household job (Figma 551:1240). A job: "I did it" (anyone in the
 * rotation) and "Needs doing", any time. A housemate's scheduled chore: no "I did it", and "Needs
 * doing" only once it is overdue, to everyone on it. One reminder every two hours per chore.
 */
export function HousemateChoreSheet({
  view,
  theme,
  completing = false,
  reminding = false,
  error,
  onComplete,
  onRemind,
  onOpenSteps,
  onOpenHistory,
  onClose,
  inline = false,
}: {
  view: HousemateSheetView
  theme: HomeVisualTheme
  completing?: boolean
  reminding?: boolean
  error?: string | null
  onComplete: () => void
  onRemind: () => void
  /** "View steps": the chore's checklist sheet. */
  onOpenSteps?: () => void
  /** "View history": everything that happened with this chore. */
  onOpenHistory: () => void
  onClose: () => void
  /** Draws the sheet in place, without the backdrop or portal (the design preview). */
  inline?: boolean
}) {
  const progressEnabled = useProgressEnabled()
  const dialogRef = useRef<HTMLElement | null>(null)
  const titleId = `${useId()}-title`
  useBackCloses(!inline, onClose)
  useDialogFocus(dialogRef, !inline, onClose, () =>
    document.querySelector<HTMLElement>(`[data-occurrence-card="${view.id}"] button`),
  )
  const reminder = view.reminder
  const sent = reminder?.state === "reminder-sent"

  const sheet = (
    <section
      aria-labelledby={titleId}
      aria-modal={inline ? undefined : true}
      className={`${styles.sheet} ${theme === "dark" ? styles.darkTheme : styles.lightTheme}`}
      ref={dialogRef}
      role="dialog"
      tabIndex={-1}
    >
      <span aria-hidden="true" className={styles.handle} />
      <div className={styles.who}>
        <AvatarCluster people={view.people} size={38} />
        <div className={styles.whoText}>
          <p className={styles.whose}>{view.whose}</p>
          <p className={styles.sub}>{view.sub}</p>
        </div>
      </div>
      <h2 className={styles.title} id={titleId}>
        {view.title}
      </h2>
      <p className={styles.status} data-sheet-tone={view.tone}>
        {view.tone === "needs" ? (
          <Bell aria-hidden="true" size={15} strokeWidth={2.2} />
        ) : view.tone === "overdue" ? (
          <CircleAlert aria-hidden="true" size={15} strokeWidth={2.2} />
        ) : (
          <Clock aria-hidden="true" size={15} strokeWidth={2.2} />
        )}
        {view.statusText}
      </p>
      <hr className={styles.divider} />
      <div className={styles.infoList}>
        {view.stepsLabel && (
          <div className={styles.info}>
            <ListChecks aria-hidden="true" size={16} strokeWidth={2} />
            <span>{view.stepsLabel}</span>
            {onOpenSteps && (
              <button
                aria-haspopup="dialog"
                aria-label={`View steps for ${view.title}`}
                className={styles.link}
                onClick={onOpenSteps}
                type="button"
              >
                View steps
              </button>
            )}
          </div>
        )}
        {view.asked && (
          <div className={styles.info}>
            <UserRound aria-hidden="true" size={16} strokeWidth={2} />
            <span>{view.asked}</span>
          </div>
        )}
        {view.lastDone && (
          <div className={styles.info}>
            <Clock aria-hidden="true" size={16} strokeWidth={2} />
            <span>{view.lastDone.label}</span>
            {/* Thanks belong to Progress: shown only when the household has it on. */}
            {progressEnabled && (
              <ThanksRow
                detail={view.lastDone.detail}
                summary={view.lastDone.thanks}
                variant="inline"
              />
            )}
          </div>
        )}
        <div className={styles.info}>
          <History aria-hidden="true" size={16} strokeWidth={2} />
          <span>History</span>
          <button
            aria-label={`View history for ${view.title}`}
            className={styles.link}
            onClick={onOpenHistory}
            type="button"
          >
            View history
          </button>
        </div>
      </div>
      {(view.canComplete || view.canRemind) && (
        <div className={styles.actions}>
          {view.canComplete && (
            <button
              aria-busy={completing}
              className={styles.primary}
              disabled={completing}
              onClick={onComplete}
              type="button"
            >
              {!completing && <Check aria-hidden="true" size={18} strokeWidth={2.6} />}
              {completing ? "Completing…" : "I did it"}
            </button>
          )}
          {view.canRemind && (
            <button
              aria-busy={reminding}
              className={sent ? styles.quiet : styles.secondary}
              disabled={sent || reminding}
              onClick={onRemind}
              type="button"
            >
              {sent ? (
                <BellRing aria-hidden="true" size={17} strokeWidth={2.2} />
              ) : (
                <Bell aria-hidden="true" size={17} strokeWidth={2.2} />
              )}
              {sent
                ? "Reminder sent"
                : reminder?.state === "remind-again"
                  ? "Remind again"
                  : "Needs doing"}
            </button>
          )}
        </div>
      )}
      {error && (
        <p className={styles.error} role="alert">
          <CircleAlert aria-hidden="true" size={13} strokeWidth={2.4} />
          {error}
        </p>
      )}
      {view.footnote && <p className={styles.footnote}>{view.footnote}</p>}
    </section>
  )

  if (inline) return sheet
  const backdrop = (
    <div
      className={styles.backdrop}
      onClick={(event) => {
        if (event.target === event.currentTarget) onClose()
      }}
    >
      {sheet}
    </div>
  )
  return typeof document === "undefined" ? backdrop : createPortal(backdrop, document.body)
}
