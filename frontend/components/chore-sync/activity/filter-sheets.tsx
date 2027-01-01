"use client"

import { useEffect, useRef, useState } from "react"
import { Check, ChevronLeft, ChevronRight } from "lucide-react"
import {
  ACTIVITY_CATEGORIES,
  activityApi,
  type ActivityCategory,
  type ActivityPersonChoice,
} from "@/lib/activity/api"
import { dayRange } from "@/lib/activity/fields"
import {
  DATE_LABELS,
  earliestDay,
  type ActivityFilters,
  type DateFilter,
} from "@/lib/activity/filters"
import { CATEGORY_WORDS } from "@/lib/activity/wording"
import { formatFullWeekdayDate, formatMonthLong } from "@/lib/datetime"
import { useRetryOnReturn } from "@/lib/use-retry-on-return"
import { CategoryIcon } from "../category-icon"
import { BottomSheet, InlineMessage, SkeletonRow, type ResolvedTheme } from "../page-parts"
import shared from "../page-parts.module.css"
import { AvatarCluster } from "../redesign/avatar-cluster"
import styles from "./activity.module.css"

type SheetProps<T> = {
  theme: ResolvedTheme
  onClose: () => void
  onApply: (picked: T) => void
}

function ShowActivity({ onClick, disabled }: { onClick: () => void; disabled?: boolean }) {
  return (
    <button
      className={`${shared.primary} ${styles.apply}`}
      disabled={disabled}
      onClick={onClick}
      type="button"
    >
      Show activity
    </button>
  )
}

function Box({ checked }: { checked: boolean }) {
  return (
    <span aria-hidden="true" className={`${shared.mark} ${styles.box}`}>
      {checked && <Check size={14} strokeWidth={3.1} />}
    </span>
  )
}

const toggled = <T,>(list: T[], item: T) =>
  list.includes(item) ? list.filter((other) => other !== item) : [...list, item]

/** What happened (Figma F1). */
export function TypeSheet({
  picked,
  theme,
  onClose,
  onApply,
}: SheetProps<ActivityCategory[]> & { picked: ActivityCategory[] }) {
  const [draft, setDraft] = useState(picked)
  return (
    <BottomSheet eyebrow="FILTER" onClose={onClose} theme={theme} title="What happened">
      <div className={shared.options}>
        {ACTIVITY_CATEGORIES.map((category) => {
          const { icon, name, hint } = CATEGORY_WORDS[category]
          return (
            <button
              aria-checked={draft.includes(category)}
              className={shared.option}
              key={category}
              onClick={() => setDraft(toggled(draft, category))}
              role="checkbox"
              type="button"
            >
              <CategoryIcon name={icon} />
              <span className={shared.rowText}>
                <strong>{name}</strong>
                <span>{hint}</span>
              </span>
              <Box checked={draft.includes(category)} />
            </button>
          )
        })}
      </div>
      <ShowActivity
        // In the list's order, however they were tapped.
        onClick={() => onApply(ACTIVITY_CATEGORIES.filter((each) => draft.includes(each)))}
      />
    </BottomSheet>
  )
}

const ROLES: Record<string, string> = { OWNER: "Owner", ADMIN: "Admin", MEMBER: "Member" }

function personHint(person: ActivityPersonChoice, viewerId: string) {
  if (person.userId === viewerId) return "You"
  if (person.kind === "DIRTYDUTY") return "Automatic changes"
  if (person.kind === "FORMER_MEMBERS") return "Deleted accounts"
  if (person.kind === "LEFT") return "Left the household"
  return ROLES[person.role ?? ""] ?? "Member"
}

/** Who did it (Figma F2): members, whoever left something behind, and DirtyDuty itself. */
export function PersonSheet({
  householdId,
  viewerId,
  picked,
  theme,
  onClose,
  onApply,
}: SheetProps<ActivityFilters["people"]> & {
  householdId: string
  viewerId: string
  picked: ActivityFilters["people"]
}) {
  const [people, setPeople] = useState<ActivityPersonChoice[] | null>(null)
  const [failed, setFailed] = useState(false)
  const [attempt, setAttempt] = useState(0)
  const askAgain = () => {
    setFailed(false)
    setAttempt((count) => count + 1)
  }
  useRetryOnReturn(failed, askAgain)
  const [draft, setDraft] = useState(() => picked.map((person) => person.key))

  useEffect(() => {
    let left = false
    activityApi
      .people(householdId)
      .then((answer) => !left && setPeople(answer.people))
      .catch(() => !left && setFailed(true))
    return () => {
      left = true
    }
  }, [attempt, householdId])

  return (
    <BottomSheet eyebrow="FILTER" onClose={onClose} theme={theme} title="Who did it">
      {failed && (
        <InlineMessage
          action={{
            label: "Try again",
            onClick: askAgain,
          }}
        >
          Couldn’t load people.
        </InlineMessage>
      )}
      {!failed && !people && (
        <div aria-label="Loading people" role="status">
          {[110, 90, 120].map((width) => (
            <SkeletonRow key={width} lines={[width, 60]} />
          ))}
        </div>
      )}
      {people && (
        <div className={shared.options}>
          {people.map((person) => (
            <button
              aria-checked={draft.includes(person.key)}
              className={shared.option}
              key={person.key}
              onClick={() => setDraft(toggled(draft, person.key))}
              role="checkbox"
              type="button"
            >
              {person.kind === "DIRTYDUTY" ? (
                <span aria-hidden="true" className={styles.robot}>
                  D
                </span>
              ) : (
                <AvatarCluster
                  people={{
                    faces: [
                      {
                        userId: person.userId,
                        initial: (Array.from(person.name.trim())[0] ?? "?").toUpperCase(),
                      },
                    ],
                    more: 0,
                  }}
                  size={38}
                />
              )}
              <span className={shared.rowText}>
                <strong>{person.name}</strong>
                <span>{personHint(person, viewerId)}</span>
              </span>
              <Box checked={draft.includes(person.key)} />
            </button>
          ))}
        </div>
      )}
      <ShowActivity
        disabled={!people}
        onClick={() =>
          onApply(
            (people ?? [])
              .filter((person) => draft.includes(person.key))
              .map(({ key, name }) => ({ key, name })),
          )
        }
      />
    </BottomSheet>
  )
}

/** When (Figma F3), and its calendar (F4) once Choose dates is picked. */
export function DateSheet({
  picked,
  today,
  theme,
  onClose,
  onApply,
}: SheetProps<DateFilter | null> & { picked: DateFilter | null; today: string }) {
  const [draft, setDraft] = useState<DateFilter["kind"] | null>(picked?.kind ?? null)
  const [choosing, setChoosing] = useState(false)
  const [range, setRange] = useState<Range>(
    picked?.kind === "DATES" ? { from: picked.from, to: picked.to } : null,
  )

  const choices = [
    { kind: null, label: "Any time" },
    ...(["TODAY", "LAST_7", "LAST_30"] as const).map((kind) => ({
      kind,
      label: DATE_LABELS[kind],
    })),
    { kind: "DATES" as const, label: "Choose dates" },
  ]

  return (
    <BottomSheet
      eyebrow="FILTER"
      onClose={onClose}
      theme={theme}
      title={choosing ? "Choose dates" : "When"}
    >
      {choosing ? (
        <Calendar onChange={setRange} range={range} today={today} />
      ) : (
        <div aria-label="When" className={shared.options} role="radiogroup">
          {choices.map(({ kind, label }) => (
            <button
              aria-checked={draft === kind}
              className={`${shared.option} ${styles.choice}`}
              key={label}
              onClick={() => {
                setDraft(kind)
                if (kind === "DATES") setChoosing(true)
              }}
              role="radio"
              type="button"
            >
              <strong>{label}</strong>
              <span aria-hidden="true" className={shared.mark}>
                {draft === kind && <Check size={14} strokeWidth={3.1} />}
              </span>
            </button>
          ))}
        </div>
      )}
      <ShowActivity
        disabled={choosing && !range}
        onClick={() => {
          if (choosing) return onApply(range && { kind: "DATES", from: range.from, to: range.to })
          if (draft === "DATES") return setChoosing(true)
          onApply(draft && { kind: draft })
        }}
      />
    </BottomSheet>
  )
}

type Range = { from: string; to: string } | null

const WEEKDAYS = ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"]
const dayKey = (month: string, day: number) => `${month}-${String(day).padStart(2, "0")}`

function monthAfter(month: string, step: 1 | -1) {
  const [year, number] = month.split("-").map(Number)
  return new Date(Date.UTC(year, number - 1 + step, 1)).toISOString().slice(0, 7)
}

/** A month at a time: the first tap starts the range, the second ends it. */
function Calendar({
  range,
  today,
  onChange,
}: {
  range: Range
  today: string
  onChange: (range: Range) => void
}) {
  const earliest = earliestDay(today)
  const [month, setMonth] = useState((range?.to ?? today).slice(0, 7))
  const [ending, setEnding] = useState(false)
  const start = useRef<HTMLButtonElement | null>(null)
  // It takes the place of the choice just tapped, so focus moves into it.
  useEffect(() => start.current?.focus(), [])

  const [year, number] = month.split("-").map(Number)
  const first = new Date(Date.UTC(year, number - 1, 1)).getUTCDay()
  const days = new Date(Date.UTC(year, number, 0)).getUTCDate()
  const focusDay = range?.to.startsWith(month) ? range.to : today

  const tap = (day: string) => {
    if (!ending || !range) {
      onChange({ from: day, to: day })
      setEnding(true)
      return
    }
    onChange(day < range.from ? { from: day, to: range.from } : { from: range.from, to: day })
    setEnding(false)
  }

  return (
    <>
      <div className={styles.month}>
        <button
          aria-label="Previous month"
          disabled={month <= earliest.slice(0, 7)}
          onClick={() => setMonth(monthAfter(month, -1))}
          type="button"
        >
          <ChevronLeft aria-hidden="true" size={18} strokeWidth={2.4} />
        </button>
        <h3 aria-live="polite">
          {formatMonthLong(`${month}-01`)} {year}
        </h3>
        <button
          aria-label="Next month"
          disabled={month >= today.slice(0, 7)}
          onClick={() => setMonth(monthAfter(month, 1))}
          type="button"
        >
          <ChevronRight aria-hidden="true" size={18} strokeWidth={2.4} />
        </button>
      </div>
      <div className={styles.calendar}>
        {WEEKDAYS.map((weekday) => (
          <span aria-hidden="true" key={weekday}>
            {weekday[0]}
          </span>
        ))}
        {Array.from({ length: days }, (_, index) => {
          const day = dayKey(month, index + 1)
          const end = day === range?.from || day === range?.to
          const inside = range && day > range.from && day < range.to
          return (
            <button
              aria-label={formatFullWeekdayDate(day)}
              aria-pressed={Boolean(end || inside)}
              data-range={end ? "end" : inside ? "inside" : undefined}
              disabled={day > today || day < earliest}
              key={day}
              onClick={() => tap(day)}
              ref={day === focusDay ? start : undefined}
              style={index === 0 ? { gridColumnStart: first + 1 } : undefined}
              type="button"
            >
              {index + 1}
            </button>
          )
        })}
      </div>
      <p aria-live="polite" className={shared.sheetText}>
        {range ? `${dayRange(range.from, range.to)}. ` : ""}You can go back 12 months.
      </p>
    </>
  )
}
