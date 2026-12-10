"use client"

import { useId, useState } from "react"
import { JOKE_TITLES, monthName, nextMonth } from "@/lib/progress/walls"
import { cn } from "@/lib/utils"
import { ShameCard } from "./walls-section"
import styles from "./wall-of-shame-setting.module.css"

const SHOWN_TITLES = 4

/** The preview is an example: a made-up housemate, never a real member or real numbers. */
const SAMPLE_MEMBER = { userId: "sample-alex", displayName: "Alex", avatarUrl: null }

/** "2026-10-01" for the month before {@code today} (a calendar date, local). */
function lastMonthOf(today: Date) {
  const year = today.getMonth() === 0 ? today.getFullYear() - 1 : today.getFullYear()
  const month = today.getMonth() === 0 ? 12 : today.getMonth()
  return `${year}-${String(month).padStart(2, "0")}-01`
}

export type WallOfShameSettingProps = {
  enabled: boolean
  /** Saving the toggle. */
  busy: boolean
  error: string
  onChange: (enabled: boolean) => void
  colorFor: (userId: string) => string
  /** For the preview's months; defaults to now. */
  today?: Date
}

/**
 * The Wall of Shame card in Household settings (Figma 471:2 dark, 474:1081 light), for owners and
 * admins only: the toggle (off by default), a live preview, the rules in plain words and the joke
 * title pool.
 */
export function WallOfShameSetting({
  enabled,
  busy,
  error,
  onChange,
  colorFor,
  today,
}: WallOfShameSettingProps) {
  const labelId = useId()
  const [allTitles, setAllTitles] = useState(false)
  const last = lastMonthOf(today ?? new Date())
  const month = monthName(last)
  const titles = allTitles ? JOKE_TITLES : JOKE_TITLES.slice(0, SHOWN_TITLES)
  return (
    <section aria-labelledby={`${labelId}-title`} className={styles.card}>
      <p className={styles.eyebrow}>Just for fun</p>
      <h2 className={styles.title} id={`${labelId}-title`}>
        Wall of Shame
      </h2>
      <p className={styles.lede}>
        A monthly joke award for whoever left the most chores unfinished. It sits under the Wall of
        Fame on&nbsp;Progress.
      </p>

      <div className={styles.toggleRow}>
        <div>
          <p className={styles.toggleLabel} id={`${labelId}-label`}>
            Show the Wall of Shame
          </p>
          <p className={styles.toggleHint}>
            {enabled
              ? "On. Everyone sees it on\u00a0Progress."
              : "Off. Turn it on and everyone sees\u00a0it."}
          </p>
        </div>
        <button
          aria-checked={enabled}
          aria-labelledby={`${labelId}-label`}
          className={cn(styles.switch, enabled && styles.switchOn)}
          data-pg-motion=""
          disabled={busy}
          onClick={() => onChange(!enabled)}
          role="switch"
          type="button"
        >
          <span className={styles.knob} />
        </button>
      </div>
      {error && (
        <p className={styles.error} role="alert">
          {error}
        </p>
      )}

      <p className={styles.subhead}>Preview · example</p>
      <div className={cn(styles.preview, !enabled && styles.previewOff)}>
        <ShameCard
          colorFor={colorFor}
          shame={{
            kind: "winner",
            eyebrow: `${month}’s joke award`,
            title: JOKE_TITLES[0],
            member: SAMPLE_MEMBER,
            unfinishedLabel: `Left unfinished in\u00a0${month}`,
            unfinished: "3 chores",
            nudge: `Shake it off in ${monthName(nextMonth(last))}: finish everything before each week closes.`,
          }}
        />
      </div>

      <p className={styles.subhead}>How it works</p>
      <ul className={styles.rules}>
        <li>Counts unfinished chores, never points.</li>
        <li>You need at least 3 chores that month to get it.</li>
        <li>Nobody qualifies? It says “Clean month, no Dust&nbsp;Bunny.”</li>
        <li>The joke title changes every month, never the same twice in a row.</li>
      </ul>

      <p className={styles.subhead}>Titles it can use</p>
      <ul className={styles.titles}>
        {titles.map((title) => (
          <li key={title}>{title}</li>
        ))}
        {JOKE_TITLES.length > SHOWN_TITLES && (
          <li>
            <button
              aria-expanded={allTitles}
              className={styles.more}
              onClick={() => setAllTitles(!allTitles)}
              type="button"
            >
              {allTitles ? "Show fewer" : `+${JOKE_TITLES.length - SHOWN_TITLES} more`}
            </button>
          </li>
        )}
      </ul>
      <p className={styles.note}>Only owners and admins can change this.</p>
    </section>
  )
}
