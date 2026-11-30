import type { StepsChipView } from "@/lib/household/steps"
import type { WeekChipView } from "@/lib/household/week-by-week"
import { AwayNote } from "./away-note"
import { StepsChip } from "./steps-sheet"
import { WeekChip } from "./week-chip"
import styles from "./card-chips.module.css"

/**
 * The chip row on a chore card, under its date line: the away note on a line of its own, then the
 * week and steps chips, wrapping. Renders nothing when there is nothing to show, so a card without
 * chips keeps its layout.
 */
export function CardChips({
  awayNote,
  weekChip,
  steps,
  title,
  onOpenSteps,
  className,
}: {
  awayNote?: string | null
  weekChip?: WeekChipView | null
  steps?: StepsChipView | null
  title: string
  onOpenSteps?: () => void
  className?: string
}) {
  if (!awayNote && !weekChip && !steps) return null
  return (
    <div className={[styles.row, className].filter(Boolean).join(" ")} data-card-chips>
      {awayNote && <AwayNote className={styles.wide} note={awayNote} />}
      <WeekChip chip={weekChip} />
      <StepsChip chip={steps} onOpen={onOpenSteps} title={title} />
    </div>
  )
}
