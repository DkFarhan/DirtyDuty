"use client"

import { ChevronLeft } from "lucide-react"
import type { CSSProperties } from "react"
import type { FameWinners, ProgressHallOfFame } from "@/lib/progress/api"
import {
  allTimeBars,
  FAME_AWARDS,
  fameCards,
  hallEmptyCopy,
  monthParts,
  monthYear,
} from "@/lib/progress/walls"
import { firstName, isFormerMember } from "@/lib/names"
import { cn } from "@/lib/utils"
import { ShinyButton } from "./shiny-button"
import { FAME_ICONS, WallFace } from "./walls-section"
import styles from "./hall-of-fame-view.module.css"

export type HallOfFameViewProps = {
  theme: "light" | "dark"
  state: "loading" | "error" | "ready"
  hall: ProgressHallOfFame | null
  householdName: string
  colorFor: (userId: string) => string
  onBack: () => void
  onRetry: () => void
  /** The household's time zone, for the empty Hall's announcement day. */
  timeZone?: string
  /** Pinned "now", for previews and tests. */
  now?: number
}

/**
 * The Hall of Fame (Figma 469:2 dark, 474:666 light): a back-button screen (no avatar ring) with
 * the latest month in gold, all-time wins per person, then the earlier months.
 */
export function HallOfFameView({
  theme,
  state,
  hall,
  householdName,
  colorFor,
  onBack,
  onRetry,
  timeZone = "UTC",
  now,
}: HallOfFameViewProps) {
  const [latest, ...earlier] = hall?.months ?? []
  const started = hall?.months.at(-1)?.month
  return (
    <div className={cn(styles.screen, theme === "dark" ? styles.dark : styles.light)}>
      <main aria-busy={state === "loading"} className={styles.scroll} data-scroll-container>
        <span aria-hidden="true" className={styles.atmosphere} />
        <header className={styles.header}>
          <div className={styles.crumbRow}>
            <button
              aria-label="Back to Progress"
              className={styles.back}
              onClick={onBack}
              type="button"
            >
              <ChevronLeft aria-hidden="true" size={20} strokeWidth={2} />
            </button>
            <p className={styles.crumb}>PROGRESS / {householdName.toUpperCase()}</p>
          </div>
          <h1 className={styles.title}>Hall of Fame.</h1>
          <p className={styles.subtitle}>Every month’s winners, kept for good.</p>
        </header>

        {state === "error" ? (
          <section className={styles.errorCard} role="alert">
            <p className={styles.errorTitle}>We couldn’t load the Hall of Fame.</p>
            <p className={styles.muted}>Check your connection and try again.</p>
            <ShinyButton onClick={onRetry}>Try again</ShinyButton>
          </section>
        ) : state !== "ready" || !hall ? (
          <div aria-label="Loading the Hall of Fame" className={styles.skeleton} role="status">
            <div className={cn(styles.shimmer, styles.skeletonHero)} />
            <div className={cn(styles.shimmer, styles.skeletonRow)} />
            <div className={cn(styles.shimmer, styles.skeletonRow)} />
          </div>
        ) : !latest && hall.upcoming ? (
          <EmptyHall now={now ?? Date.now()} timeZone={timeZone} upcoming={hall.upcoming} />
        ) : !latest ? (
          <section className={styles.emptyCard}>
            <p className={styles.emptyTitle}>No winners yet.</p>
            <p className={styles.muted}>
              Winners are named on the 1st of each month. Two or more people need at least 3 chores
              that month.
            </p>
          </section>
        ) : (
          <>
            <section aria-label={`${monthYear(latest.month)} winners`} className={styles.latest}>
              <span aria-hidden="true" className={styles.latestShine} data-pg-motion="" />
              <div className={styles.latestHead}>
                <h2 className={styles.latestTitle}>{monthYear(latest.month)}</h2>
                <span className={styles.latestChip}>Latest</span>
              </div>
              <ul className={styles.latestRow}>
                {fameCards(latest).map((card) => {
                  const Icon = FAME_ICONS[card.key]
                  return (
                    <li className={styles.latestCard} key={card.key}>
                      <Icon aria-hidden="true" className={styles.goldIcon} size={18} />
                      <span className={styles.awardLabel}>{card.label}</span>
                      {card.winner ? (
                        <>
                          <WallFace colorFor={colorFor} member={card.winner.member} size={40} />
                          <span
                            className={cn(
                              styles.winnerName,
                              isFormerMember(card.winner.member.displayName) && styles.whole,
                            )}
                          >
                            {card.winner.member.displayName}
                          </span>
                          <span className={styles.winnerStat}>{card.stat}</span>
                        </>
                      ) : (
                        <>
                          <span aria-hidden="true" className={styles.faceEmpty} />
                          <span className={cn(styles.winnerName, styles.faint)}>No winner</span>
                        </>
                      )}
                    </li>
                  )
                })}
              </ul>
            </section>

            {hall.allTime.length > 0 && (
              <section aria-labelledby="hall-all-time" className={styles.block}>
                <h2 className={styles.blockTitle} id="hall-all-time">
                  All-time wins
                </h2>
                <ol className={styles.card}>
                  {allTimeBars(hall.allTime).map((entry) => (
                    <li className={styles.winsRow} key={entry.member.userId}>
                      <WallFace colorFor={colorFor} member={entry.member} size={36} />
                      <div className={styles.winsBody}>
                        <p className={styles.winsHead}>
                          <span>{entry.member.displayName}</span>
                          <strong>{entry.total}</strong>
                        </p>
                        <span aria-hidden="true" className={styles.track}>
                          <span
                            className={styles.fill}
                            style={{ "--fill": entry.fraction } as CSSProperties}
                          />
                        </span>
                        <p className={styles.breakdown}>{entry.breakdown}</p>
                      </div>
                    </li>
                  ))}
                </ol>
              </section>
            )}

            {earlier.length > 0 && (
              <section aria-labelledby="hall-earlier" className={styles.block}>
                <h2 className={styles.blockTitle} id="hall-earlier">
                  Earlier
                </h2>
                <ol className={styles.card}>
                  {earlier.map((month) => (
                    <EarlierMonth colorFor={colorFor} key={month.month} month={month} />
                  ))}
                </ol>
              </section>
            )}

            <ul aria-label="Legend" className={styles.legend}>
              {FAME_AWARDS.map(({ key, label }) => {
                const Icon = FAME_ICONS[key]
                return (
                  <li key={key}>
                    <Icon aria-hidden="true" size={13} />
                    {label}
                  </li>
                )
              })}
            </ul>
            {started && (
              <p className={styles.footnote}>
                The Hall started in {monthYear(started)}. Winners need at least 3 chores that month.
              </p>
            )}
          </>
        )}
      </main>
    </div>
  )
}

function EarlierMonth({
  month,
  colorFor,
}: {
  month: { month: string } & FameWinners
  colorFor: (userId: string) => string
}) {
  const { name, year } = monthParts(month.month)
  return (
    <li className={styles.monthRow}>
      <div className={styles.monthName}>
        <span>{name}</span>
        <span className={styles.monthYear}>{year}</span>
      </div>
      <ul className={styles.monthWinners}>
        {fameCards(month).map((card) => {
          const Icon = FAME_ICONS[card.key]
          return (
            <li
              aria-label={`${card.label}: ${card.winner?.member.displayName ?? "no winner"}`}
              key={card.key}
            >
              <Icon aria-hidden="true" className={styles.goldIcon} size={13} />
              {card.winner ? (
                <>
                  <WallFace
                    className={styles.ringed}
                    colorFor={colorFor}
                    member={card.winner.member}
                    size={30}
                  />
                  {/* The row's aria-label already names them. */}
                  <span
                    aria-hidden="true"
                    className={cn(
                      styles.winnerFirst,
                      isFormerMember(card.winner.member.displayName) && styles.whole,
                    )}
                  >
                    {firstName(card.winner.member.displayName)}
                  </span>
                </>
              ) : (
                <span aria-hidden="true" className={styles.faceEmptySmall} />
              )}
            </li>
          )
        })}
      </ul>
    </li>
  )
}

/** No month awarded yet (Figma 487:862): three empty plinths and a countdown. */
function EmptyHall({
  upcoming,
  timeZone,
  now,
}: {
  upcoming: NonNullable<ProgressHallOfFame["upcoming"]>
  timeZone: string
  now: number
}) {
  const copy = hallEmptyCopy(upcoming, timeZone, now)
  // 2-1-3, like a podium: Most Reliable, MVP, Best Teammate.
  const plinths = [FAME_AWARDS[1], FAME_AWARDS[0], FAME_AWARDS[2]]
  return (
    <section aria-labelledby="hall-empty-title" className={styles.empty}>
      <ul aria-label="Awards still to win" className={styles.plinths}>
        {plinths.map(({ key, label }) => {
          const Icon = FAME_ICONS[key]
          return (
            <li className={cn(styles.plinth, key === "mvp" && styles.plinthFirst)} key={key}>
              <span aria-hidden="true" className={styles.mystery}>
                ?
              </span>
              <span className={styles.plinthBlock}>
                <Icon aria-hidden="true" className={styles.goldIcon} size={18} />
                <span>{label}</span>
              </span>
            </li>
          )
        })}
      </ul>
      <h2 className={styles.emptyHeadline} id="hall-empty-title">
        {copy.title}
      </h2>
      <p className={styles.emptyLine}>{copy.body}</p>
      <div className={styles.countdown}>
        <span className={styles.countdownDays}>{copy.days}</span>
        <span>
          <strong>{copy.daysLabel}</strong>
          {copy.qualify && <small>{copy.qualify}</small>}
        </span>
      </div>
    </section>
  )
}
