"use client"

import { ChevronRight, Crown, Sparkles, X } from "lucide-react"
import {
  type CSSProperties,
  type MouseEvent,
  useCallback,
  useEffect,
  useId,
  useRef,
  useState,
} from "react"
import { createPortal } from "react-dom"
import type { ProgressRecap, RecapQuests } from "@/lib/progress/api"
import { useReducedMotion } from "@/lib/progress/motion"
import { orbForWeeks } from "@/lib/progress/orbs"
import {
  houseCopy,
  nextOrbLine,
  rankingCopy,
  rankingStats,
  recapCards,
  recapEyebrow,
  recordsCopy,
  recordTag,
  thisWeekCopy,
  lateChoresLine,
  yourWeekCopy,
  yourWeekStats,
  type RecapCardKind,
} from "@/lib/progress/stories"
import { faceFor, initialOf } from "@/lib/progress/view-model"
import { cn } from "@/lib/utils"
import { useMomentDialog } from "../moments/use-moment-dialog"
import { Orb } from "../orb"
import { ShinyButton } from "../shiny-button"
import { recapQuestsCopy } from "@/lib/progress/quests"
import styles from "./stories.module.css"
import { OVERLAY_TINTS } from "@/lib/progress/status-bar-tint"

export type RecapStoriesProps = {
  recap: ProgressRecap
  householdName: string
  timeZone: string
  viewerId: string | null
  colorFor: (userId: string) => string
  /** Closing at any point marks the recap seen; "progress" then opens the Progress tab. */
  onClose: (then?: "progress") => void
  /** The card to start on (previews). */
  initialCard?: number
  /** Previews render in place, in a fixed theme, with nothing made inert. */
  inline?: { theme: "light" | "dark" }
  /** Pinned "now", for previews and tests. */
  now?: Date
}

/**
 * The Monday recap: full-screen story cards with segmented progress, tap the right half for next
 * and the left half for back, ArrowLeft/ArrowRight, Escape and the X to close. No auto-advance.
 */
export function RecapStories({
  recap,
  householdName,
  timeZone,
  viewerId,
  colorFor,
  onClose,
  initialCard = 0,
  inline,
  now,
}: RecapStoriesProps) {
  const cards = recapCards(recap)
  const [index, setIndex] = useState(Math.min(initialCard, cards.length - 1))
  const [direction, setDirection] = useState<"forward" | "back">("forward")
  const ref = useRef<HTMLDivElement>(null)
  const titleId = useId()
  const reduced = useReducedMotion()
  const close = useCallback(() => onClose(), [onClose])
  useMomentDialog(ref, close, {
    inertSelector: inline ? "" : undefined,
    tint: OVERLAY_TINTS.stories,
  })

  const go = useCallback(
    (step: 1 | -1) => {
      setDirection(step > 0 ? "forward" : "back")
      setIndex((current) => Math.min(cards.length - 1, Math.max(0, current + step)))
    },
    [cards.length],
  )

  useEffect(() => {
    const dialog = ref.current
    if (!dialog) return
    const onKey = (event: KeyboardEvent) => {
      if (event.key === "ArrowRight") {
        event.preventDefault()
        go(1)
      } else if (event.key === "ArrowLeft") {
        event.preventDefault()
        go(-1)
      }
    }
    dialog.addEventListener("keydown", onKey)
    return () => dialog.removeEventListener("keydown", onKey)
  }, [go])

  // A card change can unmount the focused button (the last card replaces "Tap to continue", the
  // first card replaces "Done"): focus goes back to the dialog, so the arrow keys keep working.
  // Focus still inside the dialog stays put; the initial mount leaves focus to the dialog's own
  // opening (and an inline preview's page alone).
  const shownIndex = useRef(index)
  useEffect(() => {
    if (shownIndex.current === index) return
    shownIndex.current = index
    const dialog = ref.current
    if (dialog && !dialog.contains(document.activeElement)) {
      dialog.focus({ preventScroll: true })
    }
  }, [index])

  const onStageClick = (event: MouseEvent<HTMLDivElement>) => {
    if ((event.target as Element).closest("button, a")) return
    const box = event.currentTarget.getBoundingClientRect()
    go(event.clientX - box.left < box.width / 2 ? -1 : 1)
  }

  const kind = cards[index]
  const last = index === cards.length - 1
  const screen = (
    <div
      aria-labelledby={titleId}
      aria-modal="true"
      className={cn(
        styles.screen,
        inline && styles.inline,
        inline && styles[inline.theme],
        reduced && styles.reduced,
      )}
      data-pg-moment=""
      data-testid="recap-stories"
      ref={ref}
      role="dialog"
      tabIndex={-1}
    >
      <div className={styles.column}>
        <ol aria-hidden="true" className={styles.segments}>
          {cards.map((card, i) => (
            <li data-on={i <= index} key={card} />
          ))}
        </ol>
        <div className={styles.topRow}>
          <div className={styles.label}>
            <p className={styles.eyebrow}>Monday recap</p>
            <p className={styles.sub}>{recapEyebrow(recap.weekStart, householdName)}</p>
          </div>
          <button aria-label="Close" className={styles.close} onClick={close} type="button">
            <span>
              <X aria-hidden="true" size={16} strokeWidth={2} />
            </span>
          </button>
        </div>
        <p aria-live="polite" className={styles.srOnly}>
          Card {index + 1} of {cards.length}
        </p>

        <div className={styles.stage} onClick={onStageClick}>
          <div className={styles.card} data-direction={direction} key={kind}>
            <Card
              colorFor={colorFor}
              kind={kind}
              now={now ?? new Date()}
              recap={recap}
              timeZone={timeZone}
              titleId={titleId}
              viewerId={viewerId}
            />
          </div>
        </div>

        <div className={styles.footer}>
          {last ? (
            <>
              <ShinyButton fullWidth onClick={() => onClose("progress")}>
                See Progress
              </ShinyButton>
              <button className={styles.textButton} onClick={close} type="button">
                Done
              </button>
            </>
          ) : (
            <button className={styles.tapHint} onClick={() => go(1)} type="button">
              Tap to continue
              <ChevronRight aria-hidden="true" size={12} strokeWidth={2} />
            </button>
          )}
        </div>
      </div>
    </div>
  )
  return inline || typeof document === "undefined" ? screen : createPortal(screen, document.body)
}

function Line({
  i,
  className,
  children,
}: {
  i: number
  className?: string
  children: React.ReactNode
}) {
  return (
    <div
      className={cn(styles.line, className)}
      data-pg-motion=""
      style={{ "--i": i } as CSSProperties}
    >
      {children}
    </div>
  )
}

function Card({
  kind,
  recap,
  titleId,
  colorFor,
  viewerId,
  now,
  timeZone,
}: {
  kind: RecapCardKind
  recap: ProgressRecap
  titleId: string
  colorFor: (userId: string) => string
  viewerId: string | null
  now: Date
  timeZone: string
}) {
  switch (kind) {
    case "week": {
      const week = recap.yourWeek
      const copy = yourWeekCopy(week)
      const late = lateChoresLine(week)
      const orb = orbForWeeks(week.streakAfter).current?.orb ?? "spark"
      const next = week.nextOrb ? nextOrbLine(week.nextOrb) : null
      return (
        <>
          <div className={styles.art}>
            <Orb
              label=""
              name={orb}
              size={210}
              state={week.streakAfter > 0 ? "earned" : "locked"}
            />
          </div>
          <div className={styles.body}>
            <Line i={0}>
              <p className={styles.eyebrow}>Your week</p>
            </Line>
            <Line i={1}>
              <h2 className={styles.title} id={titleId}>
                {copy.title}
              </h2>
            </Line>
            <Line i={2}>
              <p className={styles.text}>{copy.line}</p>
            </Line>
            <Line i={3}>
              <Stats stats={yourWeekStats(week)} />
              {late && <p className={styles.lateNote}>{late}</p>}
            </Line>
            {week.quests && (
              <Line i={4}>
                <QuestsPanel quests={week.quests} />
              </Line>
            )}
            {next && week.nextOrb && (
              <Line i={week.quests ? 5 : 4}>
                <div className={cn(styles.panel, styles.next)}>
                  <Orb
                    className={styles.nextArt}
                    label=""
                    name={week.nextOrb.orb}
                    size={40}
                    state="locked"
                  />
                  <div className={styles.nextText}>
                    <div className={styles.nextRow}>
                      <span>{next.label}</span>
                      <span>{next.count}</span>
                    </div>
                    <span aria-hidden="true" className={styles.bar}>
                      <span style={{ "--fill": next.fraction } as CSSProperties} />
                    </span>
                  </div>
                </div>
              </Line>
            )}
          </div>
        </>
      )
    }
    case "house": {
      const house = recap.house!
      const copy = houseCopy(house)
      const rate = house.rate ?? 0
      return (
        <>
          <div className={styles.art}>
            <Orb
              label=""
              name="house"
              size={190}
              state={house.stage === "seed" ? "locked" : "earned"}
            />
          </div>
          <div className={styles.body}>
            <Line i={0}>
              <p className={cn(styles.eyebrow, styles.goldEyebrow)}>The house</p>
            </Line>
            <Line i={1}>
              <h2 className={styles.title} id={titleId}>
                {copy.title}
              </h2>
            </Line>
            <Line i={2}>
              <p className={styles.text}>{copy.line}</p>
            </Line>
            <Line i={3}>
              <div className={cn(styles.panel, styles.houseBar)}>
                <div className={styles.houseRow}>
                  <span>
                    {house.done} of {house.due} chores done
                  </span>
                  <span>{Math.round(rate * 100)}%</span>
                </div>
                <div aria-hidden="true" className={styles.goalBar}>
                  <span style={{ "--fill": Math.min(1, rate) } as CSSProperties} />
                  <span className={styles.goalMarker} style={{ left: `${house.goal * 100}%` }} />
                </div>
                <span className={styles.goalLabel}>Goal {Math.round(house.goal * 100)}%</span>
              </div>
            </Line>
            <Line i={4}>
              <ul aria-label="Done by each member" className={cn(styles.panel, styles.members)}>
                {house.members.map((member) => (
                  <li key={member.userId}>
                    <Face
                      colorFor={colorFor}
                      name={member.displayName}
                      size={34}
                      userId={member.userId}
                    />
                    <span>
                      <span className={styles.srOnly}>{member.displayName}: </span>
                      {member.done} done
                    </span>
                  </li>
                ))}
              </ul>
            </Line>
          </div>
        </>
      )
    }
    case "ranking": {
      const ranking = recap.ranking!
      const copy = rankingCopy(ranking)
      const order = [ranking.top[1], ranking.top[0], ranking.top[2]].filter(Boolean)
      return (
        <>
          <div className={styles.art}>
            <ol aria-label="Top three" className={styles.podium}>
              {order.map((member) => {
                const first = member.place === 1
                const you = member.userId === viewerId
                const height = first ? 120 : member.place === 2 ? 88 : 72
                const delay = ({ 1: 160, 2: 80, 3: 0 } as Record<number, number>)[member.place] ?? 0
                return (
                  <li className={styles.spot} key={member.userId}>
                    {first && <Crown aria-hidden="true" className={styles.crown} size={18} />}
                    <span className={you ? styles.youRing : undefined}>
                      <Face
                        colorFor={colorFor}
                        name={member.displayName}
                        size={first ? 60 : 52}
                        userId={member.userId}
                      />
                    </span>
                    <span className={styles.spotName}>{you ? "You" : member.displayName}</span>
                    <span className={styles.spotPoints}>{member.points} pts</span>
                    <span
                      aria-label={`Place ${member.place}`}
                      className={cn(styles.step, first && styles.stepFirst)}
                      style={{ height, "--step-delay": `${delay}ms` } as CSSProperties}
                    >
                      {member.place}
                    </span>
                  </li>
                )
              })}
            </ol>
          </div>
          <div className={styles.body}>
            <Line i={0}>
              <p className={styles.eyebrow}>This week’s ranking</p>
            </Line>
            <Line i={1}>
              <h2 className={styles.title} id={titleId}>
                {copy.title}
              </h2>
            </Line>
            <Line i={2}>
              <p className={styles.text}>{copy.line}</p>
            </Line>
            <Line i={3}>
              <Stats stats={rankingStats(ranking)} />
            </Line>
          </div>
        </>
      )
    }
    case "records": {
      const records = recap.records
      const copy = recordsCopy(records)
      const week = thisWeekCopy(records.thisWeek, now, timeZone)
      const gold = records.newRecords.length > 0
      return (
        <>
          <div className={styles.art}>
            {gold ? (
              <>
                <span aria-hidden="true" className={styles.sunburst} />
                <ul aria-label="New records" className={styles.tags}>
                  {records.newRecords.map((record) => (
                    <li className={styles.tag} key={record.key}>
                      <Sparkles aria-hidden="true" size={16} />
                      <span>
                        <small>New record</small>
                        <strong>{recordTag(record)}</strong>
                      </span>
                    </li>
                  ))}
                </ul>
              </>
            ) : (
              <Orb
                label=""
                name={records.thisWeek.nextOrb?.orb ?? "eternal"}
                size={160}
                state="locked"
              />
            )}
          </div>
          <div className={styles.body}>
            <Line i={0}>
              <p className={cn(styles.eyebrow, gold && styles.goldEyebrow)}>Records</p>
            </Line>
            <Line i={1}>
              <h2 className={cn(styles.title, gold && styles.goldTitle)} id={titleId}>
                {copy.title}
              </h2>
            </Line>
            <Line i={2}>
              <p className={styles.text}>{copy.line}</p>
            </Line>
            <Line i={3}>
              <div className={cn(styles.panel, styles.thisWeek)}>
                <p>This week</p>
                <div className={styles.goal}>
                  <Orb
                    label=""
                    name={records.thisWeek.nextOrb?.orb ?? "eternal"}
                    size={40}
                    state="locked"
                  />
                  <span>
                    <strong>{week.goal}</strong>
                    <small>{week.chores}</small>
                  </span>
                </div>
              </div>
            </Line>
          </div>
        </>
      )
    }
  }
}

/** R1: the week's quests under the stats (Figma 511:268); absent when there were none. */
function QuestsPanel({ quests }: { quests: RecapQuests }) {
  const copy = recapQuestsCopy(quests)
  return (
    <div className={cn(styles.panel, styles.quests)} data-testid="recap-quests">
      <p className={styles.questsEyebrow}>Quests</p>
      <div className={styles.questsHead}>
        <span className={styles.questsHeadline}>{copy.headline}</span>
        <span className={styles.questsPoints}>{copy.points}</span>
      </div>
      <ul className={styles.questResults}>
        {quests.results.map((result, index) => (
          <li
            className={result.done ? styles.questDone : undefined}
            key={`${result.title}-${index}`}
          >
            <span aria-hidden="true" className={styles.questDot} />
            {result.title}
            <span className={styles.srOnly}>{result.done ? ", done" : ", not done"}</span>
          </li>
        ))}
      </ul>
      <p className={styles.questsNext}>{copy.next}</p>
    </div>
  )
}

function Stats({ stats }: { stats: { value: string; label: string }[] }) {
  return (
    <dl className={cn(styles.panel, styles.stats)}>
      {stats.map((stat) => (
        <div className={styles.stat} key={stat.label}>
          <dt className={styles.statLabel}>{stat.label}</dt>
          <dd className={styles.statValue}>{stat.value}</dd>
        </div>
      ))}
    </dl>
  )
}

function Face({
  userId,
  name,
  size,
  colorFor,
}: {
  userId: string
  name: string
  size: number
  colorFor: (userId: string) => string
}) {
  const [a, b] = faceFor(colorFor(userId))
  return (
    <span
      aria-hidden="true"
      className={styles.face}
      style={{ "--face-size": `${size}px`, "--face-a": a, "--face-b": b } as CSSProperties}
    >
      {initialOf(name)}
    </span>
  )
}
