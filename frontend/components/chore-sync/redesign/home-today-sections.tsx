"use client"

import { useEffect, useState } from "react"
import {
  ArrowLeftRight,
  Bell,
  CalendarDays,
  Check,
  ChevronRight,
  CircleAlert,
  CircleX,
  Clock,
  House,
  ListChecks,
  Plus,
  Repeat,
  Undo2,
} from "lucide-react"
import type { CardSurface } from "@/lib/household/card-feedback"
import type { StepsChipView } from "@/lib/household/steps"
import { useProgressEnabled } from "@/lib/progress/progress-context"
import { ThanksRow } from "@/components/progress/thanks/thanks-row"
import { CardChips } from "../card-chips"
import { CardFeedbackMessage } from "../card-feedback"
import { OccurrenceMoreButton } from "../occurrence-action-sheet"
import { CancelRequestButton, RequestNote } from "../requests/request-card-status"
import type { HomeHouseRow, HomeJobsSummary, HomeHouseToday, HomeStatusTone } from "./home-today"
import type {
  HomeVisualTheme,
  HomeYoursEntryViewModel,
  HomeYoursTodayViewModel,
} from "./home-screen-view"
import { AvatarCluster } from "./avatar-cluster"
import styles from "./home-today-sections.module.css"

function StatusIcon({ tone, swap }: { tone: HomeStatusTone; swap?: boolean }) {
  if (tone === "overdue") return <CircleAlert aria-hidden="true" size={15} strokeWidth={2.2} />
  if (tone === "upcoming") return <CalendarDays aria-hidden="true" size={15} strokeWidth={2.2} />
  if (tone === "cancelled") return <CircleX aria-hidden="true" size={15} strokeWidth={2.2} />
  if (tone === "needs") return <Bell aria-hidden="true" size={15} strokeWidth={2.2} />
  if (tone === "asked")
    return swap ? (
      <ArrowLeftRight aria-hidden="true" size={15} strokeWidth={2.2} />
    ) : (
      <Bell aria-hidden="true" size={15} strokeWidth={2.2} />
    )
  return <Clock aria-hidden="true" size={15} strokeWidth={2.2} />
}

function SectionHead({ id, title, label }: { id: string; title: string; label?: string }) {
  return (
    <div className={styles.heading}>
      <h2 id={id}>{title}</h2>
      {label ? <span>{label}</span> : null}
    </div>
  )
}

function EmptyLine({ title, line }: { title: string; line?: string }) {
  return (
    <div className={styles.empty}>
      <span aria-hidden="true" className={styles.emptyCheck}>
        <Check size={14} strokeWidth={2.6} />
      </span>
      <div>
        <p>{title}</p>
        {line && <span>{line}</span>}
      </div>
    </div>
  )
}

function DoneLine({
  entry,
  theme,
  onUndo,
  onOpenActions,
}: {
  entry: Extract<HomeYoursEntryViewModel, { kind: "chore" }>
  theme: HomeVisualTheme
  onUndo?: (id: string, surface: CardSurface) => void
  onOpenActions?: (id: string, surface: CardSurface) => void
}) {
  return (
    <>
      <article className={styles.doneLine} data-occurrence-card={entry.id} data-yours-state="done">
        <span aria-hidden="true" className={styles.doneCheck}>
          <Check size={16} strokeWidth={2.6} />
        </span>
        <div className={styles.doneText}>
          <h3>{entry.title}</h3>
          <p>{entry.doneLabel}</p>
        </div>
        {entry.canUndo && onUndo && (
          <button
            aria-busy={entry.undoing}
            aria-label={`Undo ${entry.title}`}
            className={styles.undoButton}
            disabled={entry.undoing}
            onClick={() => onUndo(entry.id, entry.surface)}
            type="button"
          >
            <Undo2 aria-hidden="true" size={15} strokeWidth={2.4} />
            {entry.undoing ? "Undoing…" : "Undo"}
          </button>
        )}
        {/* A skipped day's menu has Undo skip; every one has its chore's history. */}
        {entry.card.hasActions && onOpenActions && (
          <OccurrenceMoreButton
            onClick={() => onOpenActions(entry.id, entry.surface)}
            title={entry.title}
          />
        )}
      </article>
      {/* A failed Undo (or Undo skip) says why under its line, as a card does. */}
      <CardFeedbackMessage feedback={entry.card.feedback} theme={theme} />
    </>
  )
}

export interface YoursTodayHandlers {
  onComplete: (id: string, surface: CardSurface) => void
  onUndo?: (id: string, surface: CardSurface) => void
  onOpenActions?: (id: string, surface: CardSurface) => void
  onOpenSteps?: (id: string, surface: CardSurface) => void
  onCancelRequest?: (requestId: string, choreId: string) => void
  onAcceptRequest?: (requestId: string) => void
  onDeclineRequest?: (requestId: string) => void
}

/** "2 of 6 steps · View steps" (Figma 552:471): the checklist, opened from its link. */
function StepsLine({
  steps,
  title,
  onOpen,
}: {
  steps: StepsChipView | null | undefined
  title: string
  onOpen?: () => void
}) {
  if (!steps) return null
  return (
    <p className={styles.stepsLine} data-testid="steps-line">
      <ListChecks aria-hidden="true" size={14} strokeWidth={2.2} />
      <span>{steps.text}</span>
      {steps.interactive && onOpen && (
        <>
          <span aria-hidden="true">·</span>
          <button
            aria-haspopup="dialog"
            aria-label={`View steps for ${title}`}
            className={styles.viewSteps}
            data-steps-chip
            onClick={onOpen}
            type="button"
          >
            View steps
          </button>
        </>
      )}
    </p>
  )
}

/**
 * Chore card · Yours (Figma 525:73), on Home and My Chores. Due now: the filled "I did it" with the
 * accent bar. Upcoming (a later day): calendar status, outline "I did it", no bar. Cancelled: a
 * quiet card with no button.
 */
export function ChoreCard({
  entry,
  theme,
  handlers,
  anchored = false,
}: {
  entry: Extract<HomeYoursEntryViewModel, { kind: "chore" }>
  theme: HomeVisualTheme
  handlers: YoursTodayHandlers
  /** My Chores: the card carries its list anchor (#assignment-id), for opening it in view. */
  anchored?: boolean
}) {
  const chore = entry.card
  const showActions = Boolean(chore.hasActions && handlers.onOpenActions)
  const cancelRequestId = handlers.onCancelRequest ? (chore.request?.cancelRequestId ?? null) : null
  const canComplete = chore.canComplete !== false && entry.tone !== "cancelled"
  // Thanks belong to Progress: shown only when the household has it on.
  const progressEnabled = useProgressEnabled()
  return (
    <>
      <article
        className={styles.card}
        data-chore-id={anchored ? entry.id : undefined}
        data-occurrence-card={entry.id}
        data-yours-tone={entry.tone}
        id={anchored ? `assignment-${entry.id}` : undefined}
      >
        <span aria-hidden="true" className={styles.accentBar} />
        <div className={styles.titleRow}>
          <h3>{entry.title}</h3>
          {showActions && (
            <OccurrenceMoreButton
              className={styles.more}
              onClick={() => handlers.onOpenActions?.(entry.id, entry.surface)}
              title={entry.title}
            />
          )}
        </div>
        <p className={styles.status}>
          <StatusIcon tone={entry.tone} />
          <span>
            {entry.statusText}
            {/* "asked" and "needs" already say who asked, which is what movedFrom holds then. */}
            {entry.tone !== "asked" && entry.tone !== "needs" && chore.movedFrom && (
              <>
                <span aria-hidden="true"> · </span>
                <span className={styles.moved}>{chore.movedFrom}</span>
              </>
            )}
          </span>
        </p>
        {entry.detail &&
          (entry.lastDoneThanks && progressEnabled ? (
            <div className={styles.detailRow}>
              <p className={styles.detail}>{entry.detail}</p>
              <ThanksRow
                className={styles.houseThanks}
                detail={entry.lastDoneThanks.detail}
                summary={entry.lastDoneThanks.summary}
                variant="inline"
              />
            </div>
          ) : (
            <p className={styles.detail}>{entry.detail}</p>
          ))}
        <CardChips
          awayNote={entry.detail?.startsWith("Covering for") ? null : chore.awayNote}
          className={styles.chips}
          title={chore.title}
          weekChip={chore.weekChip}
        />
        <StepsLine
          onOpen={handlers.onOpenSteps && (() => handlers.onOpenSteps?.(entry.id, entry.surface))}
          steps={chore.steps}
          title={chore.title}
        />
        <RequestNote kind={chore.request?.noteKind} label={chore.request?.noteLabel} />
        {chore.request?.waitingLabel && (
          <p className={styles.detail}>{chore.request.waitingLabel}</p>
        )}
        {cancelRequestId && (
          <CancelRequestButton
            className={styles.cancelLine}
            onCancel={() => handlers.onCancelRequest?.(cancelRequestId, entry.id)}
            title={entry.title}
          />
        )}
        {canComplete && (
          <button
            aria-busy={chore.completing}
            aria-label={`${chore.completing ? "Completing" : "I did it"}: ${entry.title}`}
            className={styles.primary}
            disabled={chore.completing}
            onClick={() => handlers.onComplete(entry.id, entry.surface)}
            type="button"
          >
            {!chore.completing && <Check aria-hidden="true" size={18} strokeWidth={2.6} />}
            {chore.completing ? "Completing…" : "I did it"}
          </button>
        )}
      </article>
      <CardFeedbackMessage feedback={chore.feedback} theme={theme} />
    </>
  )
}

function RequestCard({
  entry,
  handlers,
}: {
  entry: Extract<HomeYoursEntryViewModel, { kind: "request" }>
  handlers: YoursTodayHandlers
}) {
  return (
    <article className={styles.card} data-request-id={entry.id} data-yours-tone="asked">
      <span aria-hidden="true" className={styles.accentBar} />
      <div className={styles.titleRow}>
        <h3>{entry.title}</h3>
      </div>
      <p className={styles.status}>
        <StatusIcon swap={entry.acceptLabel === "Swap"} tone="asked" />
        <span>{entry.statusText}</span>
      </p>
      <p className={styles.detail}>{entry.detail}</p>
      <div className={styles.actionPair}>
        <button
          aria-busy={entry.busy}
          className={styles.primary}
          disabled={entry.busy}
          onClick={() => handlers.onAcceptRequest?.(entry.id)}
          type="button"
        >
          {entry.acceptLabel}
        </button>
        <button
          className={styles.secondary}
          disabled={entry.busy}
          onClick={() => handlers.onDeclineRequest?.(entry.id)}
          type="button"
        >
          Not this time
        </button>
      </div>
      {entry.error && (
        <p className={styles.error} role="alert">
          <CircleAlert aria-hidden="true" size={13} strokeWidth={2.4} />
          {entry.error}
        </p>
      )}
    </article>
  )
}

export function YoursTodaySection({
  yours,
  firstChore,
  canAddChore,
  onAddChore,
  theme,
  handlers,
}: {
  yours: HomeYoursTodayViewModel
  firstChore: boolean
  canAddChore: boolean
  onAddChore?: () => void
  theme: HomeVisualTheme
  handlers: YoursTodayHandlers
}) {
  return (
    <section aria-labelledby="yours-today-title" className={styles.section}>
      <SectionHead
        id="yours-today-title"
        label={firstChore ? undefined : yours.label}
        title="Yours today"
      />
      {firstChore ? (
        <div className={styles.welcome}>
          <span aria-hidden="true" className={styles.welcomeIcon}>
            <House size={22} strokeWidth={2} />
          </span>
          <h3>{canAddChore ? "Let's add your first chore" : "No chores here yet."}</h3>
          <p>
            {canAddChore
              ? "Start with something that happens every week, like taking out the trash."
              : "Your housemates can add the first one."}
          </p>
          {canAddChore && onAddChore && (
            <button className={styles.primaryCompact} onClick={onAddChore} type="button">
              <Plus aria-hidden="true" size={18} strokeWidth={2.6} />
              Add a chore
            </button>
          )}
        </div>
      ) : yours.items.length === 0 ? (
        <EmptyLine line="Enjoy your free time." title="No chores due today." />
      ) : (
        <div className={styles.list}>
          {yours.allDone && (
            <p className={styles.allDone}>
              <Check aria-hidden="true" size={16} strokeWidth={2.6} />
              All done for today. Nice work.
            </p>
          )}
          {yours.items.map((entry) =>
            entry.kind === "request" ? (
              <RequestCard entry={entry} handlers={handlers} key={`request:${entry.id}`} />
            ) : entry.done ? (
              <DoneLine
                entry={entry}
                key={entry.id}
                theme={theme}
                onOpenActions={handlers.onOpenActions}
                onUndo={handlers.onUndo}
              />
            ) : (
              <ChoreCard entry={entry} handlers={handlers} key={entry.id} theme={theme} />
            ),
          )}
        </div>
      )}
    </section>
  )
}

function HouseRowItem({
  row,
  onOpen,
}: {
  row: HomeHouseRow
  onOpen?: (id: string, surface: CardSurface) => void
}) {
  const progressEnabled = useProgressEnabled()
  const done = row.state === "done"
  const body = (
    <>
      <AvatarCluster people={row.people} size={32} />
      <span className={styles.rowText}>
        <span className={styles.rowTitle}>{row.title}</span>
        <span className={styles.rowWho}>{row.whoLine}</span>
      </span>
      {!done && (
        <span className={styles.rowMeta} data-house-state={row.state}>
          {row.meta}
          <ChevronRight aria-hidden="true" size={16} strokeWidth={2.2} />
        </span>
      )}
    </>
  )
  return (
    <li className={styles.row} data-house-state={row.state} data-occurrence-card={row.id}>
      {done ? (
        <div className={styles.rowInner}>
          {body}
          {/* Thanks belong to Progress: shown only when the household has it on. */}
          {progressEnabled && (
            <ThanksRow
              className={styles.houseThanks}
              detail={row.thanksDetail}
              summary={row.thanks}
              variant="inline"
            />
          )}
        </div>
      ) : (
        <button
          aria-label={`${row.title}, ${row.whoLine}, ${row.meta}`}
          className={styles.rowInner}
          onClick={() => onOpen?.(row.id, row.surface)}
          type="button"
        >
          {body}
        </button>
      )}
    </li>
  )
}

export function HouseTodaySection({
  house,
  yoursToday = false,
  onOpen,
}: {
  house: HomeHouseToday
  /** The viewer has chores today themselves: then only the others are free. */
  yoursToday?: boolean
  onOpen?: (id: string, surface: CardSurface) => void
}) {
  return (
    <section aria-labelledby="house-today-title" className={styles.section}>
      <SectionHead id="house-today-title" label={house.label} title="The house today" />
      {house.rows.length === 0 ? (
        yoursToday ? (
          <EmptyLine title="Nobody else has chores today." />
        ) : (
          <EmptyLine line="The whole house gets a day off." title="Nobody has chores today." />
        )
      ) : (
        <ul className={styles.rows}>
          {house.rows.map((row) => (
            <HouseRowItem key={row.id} onOpen={onOpen} row={row} />
          ))}
        </ul>
      )}
    </section>
  )
}

/**
 * The collapsed Household jobs row (Figma 539:1022 / 544:173), straight under the house list (or
 * under Yours today for someone living alone), with no section heading of its own.
 */
export function HouseholdJobsSection({
  jobs,
  onOpen,
}: {
  jobs: HomeJobsSummary
  onOpen?: (id: string, surface: CardSurface) => void
}) {
  const [open, setOpen] = useState(false)
  return (
    <section aria-labelledby="household-jobs-title" className={styles.jobsSection}>
      <button
        aria-controls="household-jobs-list"
        aria-expanded={open}
        aria-label={`Household jobs, ${jobs.line}`}
        className={styles.jobsRow}
        onClick={() => setOpen((value) => !value)}
        type="button"
      >
        <span aria-hidden="true" className={styles.jobsTile}>
          <Repeat size={18} strokeWidth={2.2} />
        </span>
        <span className={styles.jobsText}>
          <span className={styles.jobsTitle} id="household-jobs-title">
            Household jobs
          </span>
          <span className={styles.jobsLine}>{jobs.line}</span>
        </span>
        <ChevronRight
          aria-hidden="true"
          className={styles.jobsChevron}
          data-open={open || undefined}
          size={18}
          strokeWidth={2.2}
        />
      </button>
      {open && (
        <>
          <ul className={styles.rows} id="household-jobs-list">
            {jobs.rows.map((row) => (
              <HouseRowItem key={row.id} onOpen={onOpen} row={row} />
            ))}
          </ul>
          <p className={styles.footnote}>
            Tap a job to do it yourself or remind whoever&apos;s turn it is.
          </p>
        </>
      )}
    </section>
  )
}

const UNDO_TOAST_MS = 6000

/** "Marked done · Undo" for six seconds after "I did it". */
export function UndoToast({
  message,
  onUndo,
  onDismiss,
}: {
  message: string
  onUndo: () => void
  onDismiss: () => void
}) {
  useEffect(() => {
    const timer = window.setTimeout(onDismiss, UNDO_TOAST_MS)
    return () => window.clearTimeout(timer)
  }, [message, onDismiss])
  return (
    <div aria-live="polite" className={styles.toast} role="status">
      <Check aria-hidden="true" size={18} strokeWidth={2.6} />
      <p>{message}</p>
      <button onClick={onUndo} type="button">
        Undo
      </button>
    </div>
  )
}
