"use client"

import type { ReactNode, RefObject } from "react"
import { ArrowRight, ChevronDown, ChevronUp } from "lucide-react"
import type { ActivityRow } from "@/lib/activity/api"
import { groupByDay } from "@/lib/activity/days"
import {
  eventWording,
  groupItemTitle,
  rowWording,
  type FromTo,
  type Scope,
} from "@/lib/activity/wording"
import { formatClockTime } from "@/lib/datetime"
import { CategoryIcon, categoryTint } from "../category-icon"
import { InlineMessage, SkeletonRow } from "../page-parts"
import shared from "../page-parts.module.css"
import styles from "./activity.module.css"

/** The rows by day, each a coloured thread of what happened (Figma A2, A8, A9, H1). */
export function ActivityDays({
  rows,
  timeZone,
  today,
  scope,
  search = "",
  opened,
  onToggle,
  onOpen,
}: {
  rows: ActivityRow[]
  timeZone: string
  today: string
  scope: Scope
  /** Shown in the accent colour where it matches. */
  search?: string
  opened: string[]
  onToggle: (rowId: string) => void
  onOpen: (row: ActivityRow) => void
}) {
  return groupByDay(rows, timeZone, today).map(({ day, heading, date, rows: ofDay }) => (
    <section aria-label={heading} className={shared.group} key={day}>
      <div className={shared.groupHeading}>
        <h2>{heading}</h2>
        {date && <p>{date}</p>}
      </div>
      <ul className={styles.timeline}>
        {ofDay.map((row) => (
          <Row
            key={row.id}
            onOpen={() => onOpen(row)}
            onToggle={() => onToggle(row.id)}
            opened={opened.includes(row.id)}
            row={row}
            scope={scope}
            search={search}
            timeZone={timeZone}
          />
        ))}
      </ul>
    </section>
  ))
}

function Row({
  row,
  timeZone,
  scope,
  search,
  opened,
  onToggle,
  onOpen,
}: {
  row: ActivityRow
  timeZone: string
  scope: Scope
  search: string
  opened: boolean
  onToggle: () => void
  onOpen: () => void
}) {
  const { icon, sentence, detail, change } = rowWording(row, timeZone, scope)
  const time = formatClockTime(row.events[0].occurredAt, timeZone)
  const group = row.events.length > 1
  return (
    <li className={`${styles.row} ${categoryTint}`} data-category={icon}>
      <span className={styles.thread}>
        <CategoryIcon name={icon} />
      </span>
      <div className={styles.text}>
        <button aria-haspopup="dialog" className={styles.open} onClick={onOpen} type="button">
          <span className={styles.line}>
            <span className={styles.sentence}>
              {sentence.map((part, index) =>
                part.strong ? (
                  <strong key={index}>
                    <Marked search={search} text={part.text} />
                  </strong>
                ) : (
                  part.text
                ),
              )}
              <span className="sr-only">. </span>
            </span>
            <span className={styles.time}>
              {time}
              <span className="sr-only">. </span>
            </span>
          </span>
          {change ? (
            <Change change={change} search={search} />
          ) : (
            detail && (
              <span className={styles.detail}>
                <Marked search={search} text={detail} />
              </span>
            )
          )}
        </button>
        {group && (
          <button aria-expanded={opened} className={styles.toggle} onClick={onToggle} type="button">
            {opened ? "Show less" : `Show all ${row.events.length}`}
            {opened ? (
              <ChevronUp aria-hidden="true" size={14} strokeWidth={2.6} />
            ) : (
              <ChevronDown aria-hidden="true" size={14} strokeWidth={2.6} />
            )}
          </button>
        )}
        {group && opened && (
          <ul className={styles.items}>
            {row.events.map((event) => {
              const item = eventWording(event, timeZone, scope)
              return (
                <li key={event.id}>
                  <span className={styles.itemTitle}>
                    <Marked search={search} text={groupItemTitle(event)} />
                  </span>
                  {item.change ? (
                    <Change change={item.change} search={search} />
                  ) : (
                    item.detail && <span className={styles.detail}>{item.detail}</span>
                  )}
                </li>
              )
            })}
          </ul>
        )}
      </div>
    </li>
  )
}

/** "Fri, Dec 25 → Sun, Dec 27"; a long value takes a second line, starting with the arrow. */
export function Change({ change, search = "" }: { change: FromTo; search?: string }) {
  return (
    <span className={styles.change}>
      <span>
        <span className="sr-only">From </span>
        <Marked search={search} text={change.from} />
      </span>
      <span>
        <ArrowRight aria-hidden="true" size={16} strokeWidth={2.7} />
        <span className="sr-only"> to </span>
        <span>
          <Marked search={search} text={change.to} />
        </span>
      </span>
    </span>
  )
}

/** The text with each match of the search in the accent colour. */
function Marked({ text, search }: { text: string; search: string }): ReactNode {
  if (!search) return text
  // Folding case can change a text's length ("İ"): then positions don't line up, so none is marked.
  const folded = text.toLowerCase()
  const wanted = search.toLowerCase()
  if (folded.length !== text.length) return text
  const pieces: ReactNode[] = []
  let from = 0
  for (let at = folded.indexOf(wanted); at >= 0; at = folded.indexOf(wanted, from)) {
    pieces.push(text.slice(from, at))
    pieces.push(
      <span className={styles.match} key={at}>
        {text.slice(at, at + wanted.length)}
      </span>,
    )
    from = at + wanted.length
  }
  return [...pieces, text.slice(from)]
}

/** What follows the loaded rows: the next page coming, or why it didn't. */
export function ActivityEnd({
  nextCursor,
  older,
  endRef,
  onRetry,
}: {
  nextCursor: string | null
  older: "idle" | "loading" | "failed"
  endRef: RefObject<HTMLDivElement | null>
  onRetry: () => void
}) {
  if (!nextCursor) return null
  if (older === "failed") {
    return (
      <InlineMessage action={{ label: "Try again", onClick: onRetry }}>
        Couldn’t load older activity.
      </InlineMessage>
    )
  }
  return (
    <div
      aria-label={older === "loading" ? "Loading older activity" : undefined}
      className={shared.card}
      ref={endRef}
      role={older === "loading" ? "status" : undefined}
    >
      <SkeletonRow lines={[190, 120]} />
    </div>
  )
}

const SKELETON_LINES = [
  [200, 130],
  [170, 90],
  [220, 150],
  [150, 110],
  [190, 140],
  [180, 100],
]

export function ActivitySkeleton({ label, rows = 6 }: { label: string; rows?: number }) {
  return (
    <div aria-label={label} className={shared.group} role="status">
      <span className={shared.skeleton} style={{ width: 90, height: 18 }} />
      <div className={styles.loading}>
        {SKELETON_LINES.slice(0, rows).map((lines) => (
          <SkeletonRow key={lines.join("-")} lines={lines} />
        ))}
      </div>
    </div>
  )
}
