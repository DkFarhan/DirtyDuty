"use client"

import { useId, useRef } from "react"
import { createPortal } from "react-dom"
import { Bell, BellRing, Check, CircleAlert, Clock } from "lucide-react"
import { useProgress, useProgressEnabled } from "@/lib/progress/progress-context"
import { faceFor } from "@/lib/progress/view-model"
import { ThanksRow } from "@/components/progress/thanks/thanks-row"
import { useDialogFocus } from "../use-dialog-focus"
import type { HousemateSheetView } from "./home-today"
import type { HomeVisualTheme } from "./home-screen-view"
import styles from "./housemate-chore-sheet.module.css"

/**
 * Someone else's chore or a household job (Figma 531:375): "I did it" takes it over (the doer
 * gets the credit); "Remind Sam" sends a push, one every two hours per chore.
 */
export function HousemateChoreSheet({
  view,
  theme,
  completing = false,
  reminding = false,
  error,
  onComplete,
  onRemind,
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
  onClose: () => void
  /** Draws the sheet in place, without the backdrop or portal (the design preview). */
  inline?: boolean
}) {
  const { colorFor } = useProgress()
  const progressEnabled = useProgressEnabled()
  const dialogRef = useRef<HTMLElement | null>(null)
  const titleId = `${useId()}-title`
  useDialogFocus(dialogRef, !inline, onClose, () =>
    document.querySelector<HTMLElement>(`[data-occurrence-card="${view.id}"] button`),
  )
  const [from, to] = faceFor(view.ownerId ? colorFor(view.ownerId) : "neutral")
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
        <span
          aria-hidden="true"
          className={styles.avatar}
          style={{ background: `linear-gradient(135deg, ${from}, ${to})` }}
        >
          {view.initial}
        </span>
        <div>
          <p className={styles.whose}>{view.whose}</p>
          <p className={styles.sub}>{view.sub}</p>
        </div>
      </div>
      <h2 className={styles.title} id={titleId}>
        {view.title}
      </h2>
      <p className={styles.status} data-sheet-tone={view.tone}>
        {view.tone === "overdue" ? (
          <CircleAlert aria-hidden="true" size={15} strokeWidth={2.2} />
        ) : (
          <Clock aria-hidden="true" size={15} strokeWidth={2.2} />
        )}
        {view.statusText}
      </p>
      {view.lastDone && (
        <>
          <hr className={styles.divider} />
          <div className={styles.info}>
            <Clock aria-hidden="true" size={16} strokeWidth={2} />
            <span>{view.lastDone.label}</span>
            {progressEnabled && (
              <ThanksRow
                detail={view.lastDone.detail}
                summary={view.lastDone.thanks}
                variant="inline"
              />
            )}
          </div>
        </>
      )}
      {(view.canComplete || view.remindLabel) && (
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
              {completing ? "Completing..." : "I did it"}
            </button>
          )}
          {view.remindLabel && (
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
                  : view.remindLabel}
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
