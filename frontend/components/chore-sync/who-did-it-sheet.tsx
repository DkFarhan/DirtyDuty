"use client"

import { useEffect, useId, useRef, useState, type PointerEvent } from "react"
import { createPortal } from "react-dom"
import { Check, ChevronRight } from "lucide-react"
import { useProgress } from "@/lib/progress/progress-context"
import { faceFor, initialOf } from "@/lib/progress/view-model"
import type { AssignmentDTO } from "@/lib/household/chores"
import type { CreditPerson } from "@/lib/household/credits"
import { categoryWithShortRepeat } from "@/lib/household/household-jobs"
import { useDialogFocus } from "./use-dialog-focus"
import { useBackCloses } from "./use-back-closes"
import shell from "./redesign/housemate-chore-sheet.module.css"
import styles from "./who-did-it-sheet.module.css"

/** How far the sheet must be dragged down before letting go closes it. */
const DRAG_CLOSE_PX = 80

function firstName(name: string) {
  return name.trim().split(/\s+/)[0] || name
}

/** Overlapping faces in the member colours (neutral while Progress loads or is off). */
function Faces({ people, size }: { people: CreditPerson[]; size: "header" | "button" | "row" }) {
  const { colorFor } = useProgress()
  return (
    <span aria-hidden="true" className={styles.faces} data-size={size}>
      {people.map((person) => {
        const [from, to] = faceFor(colorFor(person.userId))
        return (
          <span
            className={styles.face}
            key={person.userId}
            style={{ backgroundImage: `linear-gradient(135deg, ${from}, ${to})` }}
          >
            {initialOf(person.displayName)}
          </span>
        )
      })}
    </span>
  )
}

/**
 * "Who did it?" (C-b, Figma 594:134 dark, 595:134 light): after "I did it" on a turn shared by two
 * or more people, the viewer says who did it with them. Everyone included is credited with the
 * points and gets a heads-up. `people` is who may be included, the viewer first (assignees away
 * that day are already left out). Closing it (drag down, tap outside, Escape) completes nothing.
 */
export function WhoDidItSheet({
  assignment,
  people,
  theme,
  onChoose,
  onClose,
  inline = false,
  initialStep = "choose",
}: {
  assignment: AssignmentDTO
  people: CreditPerson[]
  theme: "dark" | "light"
  /** The ids to credit, the viewer's first. */
  onChoose: (creditedUserIds: string[]) => void
  onClose: () => void
  /** Draws the sheet in place, without the backdrop or portal (design previews). */
  inline?: boolean
  initialStep?: "choose" | "pick"
}) {
  const [viewer, ...others] = people
  const [step, setStep] = useState<"choose" | "pick">(initialStep)
  const [picked, setPicked] = useState<ReadonlySet<string>>(() => new Set([viewer.userId]))
  const [drag, setDrag] = useState(0)
  const dragStart = useRef<number | null>(null)
  const dragged = useRef(0)
  const dialogRef = useRef<HTMLElement | null>(null)
  const firstRowRef = useRef<HTMLButtonElement | null>(null)
  const pickWhoRef = useRef<HTMLButtonElement | null>(null)
  /** Set by "Pick who" and "Back": the step's new content takes focus once it's drawn. */
  const stepChanged = useRef(false)
  const titleId = `${useId()}-title`
  // Focus on open, Tab kept inside, Escape closes, and focus goes back to the card on close.
  useBackCloses(!inline, onClose)
  useDialogFocus(dialogRef, !inline, onClose, () =>
    document.querySelector<HTMLElement>(`[data-occurrence-card="${assignment.id}"] button`),
  )
  // The control that changed the step is gone: the list's first row takes focus in Pick who, and
  // "Pick who" again after Back, so keyboard and screen reader users carry on where they were.
  useEffect(() => {
    if (!stepChanged.current) return
    stepChanged.current = false
    ;(step === "pick" ? firstRowRef : pickWhoRef).current?.focus()
  }, [step])
  const changeStep = (next: "choose" | "pick") => {
    stepChanged.current = true
    setStep(next)
  }

  const two = people.length === 2
  const whose = two
    ? `You & ${firstName(others[0].displayName)}'s chore`
    : `Shared by ${people.length}`
  const everyone = people.map((person) => person.userId)

  // Drag the handle down: past the threshold it closes, else it springs back. Only the handle, so
  // the rest of the sheet scrolls normally on touch when it is taller than the screen allows.
  const onPointerDown = (event: PointerEvent<HTMLElement>) => {
    dragStart.current = event.clientY
    event.currentTarget.setPointerCapture?.(event.pointerId)
  }
  const onPointerMove = (event: PointerEvent<HTMLElement>) => {
    if (dragStart.current === null) return
    dragged.current = Math.max(0, event.clientY - dragStart.current)
    setDrag(dragged.current)
  }
  const onPointerEnd = () => {
    if (dragStart.current === null) return
    dragStart.current = null
    const distance = dragged.current
    dragged.current = 0
    if (distance > DRAG_CLOSE_PX) onClose()
    else setDrag(0)
  }

  const toggle = (userId: string) =>
    setPicked((current) => {
      const next = new Set(current)
      if (next.has(userId)) next.delete(userId)
      else next.add(userId)
      return next
    })
  const pickedIds = everyone.filter((id) => picked.has(id))

  const sheet = (
    <section
      aria-labelledby={titleId}
      aria-modal={inline ? undefined : true}
      className={`${shell.sheet} ${styles.sheet} ${theme === "dark" ? shell.darkTheme : shell.lightTheme}`}
      data-dragging={drag > 0 ? "true" : undefined}
      data-who-did-it-step={step}
      ref={dialogRef}
      role="dialog"
      style={drag > 0 ? { transform: `translateY(${drag}px)` } : undefined}
      tabIndex={-1}
    >
      <div
        aria-hidden="true"
        className={styles.grabber}
        data-testid="who-did-it-handle"
        onPointerCancel={onPointerEnd}
        onPointerDown={onPointerDown}
        onPointerMove={onPointerMove}
        onPointerUp={onPointerEnd}
      >
        <span className={shell.handle} />
      </div>
      <div className={shell.who}>
        <Faces people={people} size="header" />
        <div className={shell.whoText}>
          <p className={shell.whose}>{whose}</p>
          <p className={shell.sub}>{categoryWithShortRepeat(assignment)}</p>
        </div>
      </div>
      <div className={styles.heading}>
        <h2 className={shell.title} id={titleId}>
          Who did it?
        </h2>
        <p className={styles.subtitle}>
          {step === "pick"
            ? "Pick everyone who helped. They each get the points."
            : `${assignment.title} · everyone you include gets the points.`}
        </p>
      </div>
      <hr className={shell.divider} />
      {step === "choose" ? (
        <>
          <div className={styles.stack}>
            <button className={styles.primary} onClick={() => onChoose(everyone)} type="button">
              <Faces people={people} size="button" />
              {two ? "We did it together" : "We all did it"}
            </button>
            <button
              className={styles.secondary}
              onClick={() => onChoose([viewer.userId])}
              type="button"
            >
              <Faces people={[viewer]} size="button" />
              Just me
            </button>
            {!two && (
              <button
                className={styles.link}
                onClick={() => changeStep("pick")}
                ref={pickWhoRef}
                type="button"
              >
                Pick who
                <ChevronRight aria-hidden="true" size={16} strokeWidth={2.4} />
              </button>
            )}
          </div>
          <p className={shell.footnote}>
            {two
              ? `${firstName(others[0].displayName)} gets a heads-up if you include them.`
              : "Anyone you include gets a heads-up."}
          </p>
        </>
      ) : (
        <>
          <ul aria-label="Who helped" className={styles.rows}>
            {people.map((person, index) => {
              const you = person.userId === viewer.userId
              const checked = picked.has(person.userId)
              return (
                <li key={person.userId}>
                  <button
                    aria-checked={checked}
                    aria-disabled={you || undefined}
                    className={styles.row}
                    onClick={() => {
                      if (!you) toggle(person.userId)
                    }}
                    ref={index === 0 ? firstRowRef : undefined}
                    role="checkbox"
                    type="button"
                  >
                    <Faces people={[person]} size="row" />
                    <span className={styles.rowText}>
                      <span className={styles.rowName}>
                        {you ? "You" : firstName(person.displayName)}
                      </span>
                      {you && <span className={styles.rowCaption}>That&apos;s you</span>}
                    </span>
                    <span aria-hidden="true" className={styles.check} data-checked={checked}>
                      {checked && <Check size={15} strokeWidth={3} />}
                    </span>
                  </button>
                </li>
              )
            })}
          </ul>
          <div className={styles.stack}>
            <button className={styles.primary} onClick={() => onChoose(pickedIds)} type="button">
              Done · {pickedIds.length} {pickedIds.length === 1 ? "person" : "people"}
            </button>
            <button className={styles.secondary} onClick={() => changeStep("choose")} type="button">
              Back
            </button>
          </div>
        </>
      )}
    </section>
  )

  if (inline) return sheet
  const backdrop = (
    <div
      className={shell.backdrop}
      onClick={(event) => {
        if (event.target === event.currentTarget) onClose()
      }}
    >
      {sheet}
    </div>
  )
  return typeof document === "undefined" ? backdrop : createPortal(backdrop, document.body)
}
