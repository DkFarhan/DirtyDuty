"use client"

import type { CardRequestView } from "@/lib/household/requests"
import { CardChips } from "../card-chips"
import { MyWeeksRow } from "../week-chip"
import type { StepsChipView } from "@/lib/household/steps"
import type { MyWeeksLine, WeekChipView } from "@/lib/household/week-by-week"
import { RequestNote, WaitingChip } from "../requests/request-card-status"
import { Fragment, type CSSProperties, type ReactNode } from "react"
import type { CardFeedbackView, CardSurface } from "@/lib/household/card-feedback"
import { CardFeedbackMessage } from "../card-feedback"
import { OccurrenceMoreButton } from "../occurrence-action-sheet"
import { BottomNav } from "../bottom-nav"
import { HeaderProgressRing } from "@/components/progress/header-ring"
import { useProgressEnabled } from "@/lib/progress/progress-context"
import { QuestNudgeSlot } from "@/components/progress/quests/quest-nudge"
import { StreakRiskSlot } from "@/components/progress/streak-risk/streak-risk-banner"
import { useThanks } from "@/lib/progress/thanks-context"
import type { ThanksSummary } from "@/lib/progress/thanks"
import type {
  HomeHouseToday,
  HomeJobsSummary,
  HomeUpcomingOwner,
  HomeYoursChore,
  HomeYoursRequest,
} from "./home-today"
import {
  HouseTodaySection,
  HouseholdJobsSection,
  UndoToast,
  YoursTodaySection,
} from "./home-today-sections"
import { ThanksTodayCard } from "@/components/progress/thanks/thanks-today-card"
import cardTokens from "./chore-card-tokens.module.css"
import styles from "./home-screen-view.module.css"

export type HomeVisualTheme = "dark" | "light"
export type HomeNavigationDestination =
  "home" | "my-chores" | "board" | "household" | "profile" | "progress"
export type HomeViewStatus = "loading" | "loaded" | "error"

export interface HomeChoreViewModel {
  id: string
  title: string
  category: string
  scheduledLabel: string
  durationLabel?: string
  assignedTo: string
  status?: "PENDING" | "COMPLETED" | "CANCELLED" | "SKIPPED"
  /** "Moved from Tue" when moved to another day. */
  movedFrom?: string | null
  /** "Sam is away, so it skipped to you" (Away mode). */
  awayNote?: string | null
  /** Week by week: "Your week · until Sun, Dec 7". */
  weekChip?: WeekChipView | null
  /** "2 of 5 steps" when the chore has a checklist (E12). */
  steps?: StepsChipView | null
  /** Hand-off and swap requests: waiting chip, accepted note, Cancel request (E11). */
  request?: CardRequestView
  /** The viewer may move, skip, undo or reassign this occurrence. */
  hasActions?: boolean
  completedBy?: string | null
  overdue?: boolean
  canComplete?: boolean
  completing?: boolean
  /** The result of the last action taken from this card, shown under it. */
  feedback?: CardFeedbackView
  /** Thanks on a completed occurrence (Progress phase 7). */
  thanks?: ThanksSummary | null
  /** "Washroom, done today on time", for the sticker sheet. */
  thanksDetail?: string
}

interface HomeUpcomingChoreViewModel {
  id: string
  title: string
  category: string
  timeLabel: string
  skipped?: boolean
  movedFrom?: string | null
  /** "Sam is away, so it skipped to you" (Away mode). */
  awayNote?: string | null
  /** Week by week: "Your week · until Sun, Dec 7". */
  weekChip?: WeekChipView | null
  steps?: StepsChipView | null
  /** Hand-off and swap requests: waiting chip, accepted note, Cancel request (E11). */
  request?: CardRequestView
  hasActions?: boolean
  feedback?: CardFeedbackView
  /** "You" or "Sam" after the category; null for someone living alone. */
  owner?: HomeUpcomingOwner | null
}

export type HomeYoursEntryViewModel =
  | (HomeYoursChore & { card: HomeChoreViewModel; undoing: boolean })
  | (HomeYoursRequest & { busy: boolean; error: string | null })

export interface HomeYoursTodayViewModel {
  label: string
  allDone: boolean
  items: HomeYoursEntryViewModel[]
}

export interface HomeUpcomingGroupViewModel {
  dateLabel: string
  chores: HomeUpcomingChoreViewModel[]
}

interface HomePushNoticeViewModel {
  heading: string
  message: string | null
  actionLabel: string
}

export interface HomeScreenViewModel {
  status: HomeViewStatus
  errorMessage?: string
  refreshError?: string
  actionError?: string
  notificationCountError?: string
  boardError?: string
  pushNotice?: HomePushNoticeViewModel | null
  displayName: string
  greeting: string
  dateLabel: string
  householdName: string
  notificationCount: number
  householdWeek: {
    completedCount: number
    totalCount: number
  }
  personalWeek: {
    title: string
    message: string
    completedCount: number
    assignedCount: number
    dueTodayCount: number
    overdueCount: number
  }
  /** The viewer's chores today, done ones as slim lines, and requests to them. */
  yoursToday: HomeYoursTodayViewModel
  /** Everyone else's chores today; null for someone living alone. */
  houseToday?: HomeHouseToday | null
  /** The collapsed Household jobs row; null when no job is left for it. */
  jobsSummary?: HomeJobsSummary | null
  upcomingDateLabel: string
  upcomingChores: HomeUpcomingChoreViewModel[]
  upcomingGroups?: HomeUpcomingGroupViewModel[]
  /** Remind requests in flight. */
  flaggingIds?: string[]
  /** "Your weeks: Kitchen chores": the viewer's Week by week chores this period. */
  myWeeks?: MyWeeksLine | null
  /**
   * A household with no chores yet: the "Let's add your first chore" welcome instead of the week
   * and chore sections; the house and Up next stay hidden. Owners and admins get the button.
   */
  firstChore?: boolean
  basics?: { canManage: boolean; adding: boolean; error: string | null } | null
}

export interface HomeScreenViewProps {
  theme: HomeVisualTheme
  viewModel: HomeScreenViewModel
  activeDestination: HomeNavigationDestination
  onCompleteChore: (choreId: string, surface?: CardSurface) => void
  /** Opens the move, skip and reassign sheet for one occurrence. */
  onOpenChoreActions?: (choreId: string, surface?: CardSurface) => void
  /** Undo "I did it" (the done line, and the toast). */
  onUndoChore?: (choreId: string, surface: CardSurface) => void
  /** Opens the sheet for a housemate's chore or a household job: I did it / Remind. */
  onOpenHouseChore?: (choreId: string, surface: CardSurface) => void
  /** Take it / Swap, and Not this time, on a request to the viewer. */
  onAcceptRequest?: (requestId: string) => void
  onDeclineRequest?: (requestId: string) => void
  /** "Marked done · Undo" for six seconds after "I did it". */
  /** {@link id} is the chore it undoes: a new one gets its own toast and a fresh 6 s. */
  undoToast?: { id: string; message: string; onUndo: () => void; onDismiss: () => void } | null
  /** Opens a chore's checklist tick sheet (E12). */
  onOpenSteps?: (choreId: string, surface?: CardSurface) => void
  onRetry: () => void
  onRetryNotificationCount?: () => void
  onRetryBoard?: () => void
  onPushAction?: () => void
  onOpenNotifications: () => void
  onNavigate: (destination: HomeNavigationDestination) => void
  /** The Board section, shown at the very end of Home after every chore section. */
  boardSection?: ReactNode
  /** Cancels the viewer's own open request from their card. */
  onCancelRequest?: (requestId: string, choreId: string) => void
  /** "Add a chore" on the first-chore welcome: Quick create. */
  onAddChore?: () => void
}

function percentage(completedCount: number, totalCount: number) {
  if (totalCount <= 0) return 0
  return Math.round((completedCount / totalCount) * 100)
}

/** A plain count ("0", "3", "12"): no zero padding. */
function statCount(value: number) {
  return String(Math.max(0, value))
}

/** "2 people thanked you today" (Progress phase 7), above Yours today when there are any. */
function ThanksTodaySlot() {
  const { today } = useThanks()
  if (!today || today.count === 0) return null
  return (
    <div className={`${styles.thanksToday} ${styles.thanksTodaySlot}`}>
      <p className={styles.thanksTodayLabel}>Done today</p>
      <ThanksTodayCard today={today} />
    </div>
  )
}

function SectionHeading({
  id,
  title,
  count,
  countLabel,
}: {
  id: string
  title: string
  count: number
  countLabel: string
}) {
  return (
    <div className={styles.sectionHeading}>
      <h2 id={id}>{title}</h2>
      <span className={styles.countBadge}>
        {count} {countLabel}
      </span>
    </div>
  )
}

export function HomeScreenView({
  theme,
  viewModel,
  activeDestination,
  onCompleteChore,
  onOpenChoreActions,
  onUndoChore,
  onOpenHouseChore,
  onAcceptRequest,
  onDeclineRequest,
  undoToast,
  onOpenSteps,
  onRetry,
  onRetryNotificationCount = onRetry,
  onRetryBoard = onRetry,
  onPushAction = onRetry,
  onOpenNotifications,
  onNavigate,
  boardSection,
  onCancelRequest,
  onAddChore,
}: HomeScreenViewProps) {
  const progressEnabled = useProgressEnabled()
  const firstChore = viewModel.status === "loaded" && Boolean(viewModel.firstChore)
  const householdProgress = percentage(
    viewModel.householdWeek.completedCount,
    viewModel.householdWeek.totalCount,
  )
  const personalProgress = percentage(
    viewModel.personalWeek.completedCount,
    viewModel.personalWeek.assignedCount,
  )
  const ringStyle = {
    "--completion": `${householdProgress}%`,
  } as CSSProperties
  const upcomingGroups =
    viewModel.upcomingGroups ??
    (viewModel.upcomingChores.length > 0
      ? [{ dateLabel: viewModel.upcomingDateLabel, chores: viewModel.upcomingChores }]
      : [])

  return (
    <div
      className={`${styles.screen} ${theme === "dark" ? styles.darkTheme : styles.lightTheme} ${
        theme === "dark" ? cardTokens.dark : cardTokens.light
      }`}
      data-preview-theme={theme}
    >
      <main
        aria-busy={viewModel.status === "loading"}
        className={styles.scrollContent}
        data-scroll-container
      >
        <span aria-hidden="true" className={styles.backgroundAtmosphereCyan} />
        <span aria-hidden="true" className={styles.backgroundAtmosphereTwilight} />
        <header className={styles.header}>
          {/* Progress on: the avatar ring takes the corner it has on every main tab. */}
          <HeaderProgressRing />
          <div className={styles.topBar}>
            <p className={styles.dateLabel}>{viewModel.dateLabel}</p>
            <div className={styles.headerActions}>
              <button
                aria-label={
                  viewModel.notificationCount > 0
                    ? `Notifications, ${viewModel.notificationCount} unread`
                    : "Notifications"
                }
                className={styles.notificationButton}
                onClick={onOpenNotifications}
                type="button"
              >
                <span aria-hidden="true" className={styles.notificationGlass} />
                <span aria-hidden="true" className={styles.bellIcon} />
                {viewModel.notificationCount > 0 && (
                  <span className={styles.notificationBadge}>
                    {viewModel.notificationCount > 99 ? "99+" : viewModel.notificationCount}
                  </span>
                )}
              </button>
              {progressEnabled ? null : (
                <span
                  aria-label={`${viewModel.displayName} profile`}
                  className={styles.avatar}
                  role="img"
                >
                  <span aria-hidden="true" className={styles.avatarGlass} />
                  <span aria-hidden="true" className={styles.avatarRim} />
                  <span aria-hidden="true" className={styles.avatarArt} />
                  <span className={styles.avatarInitial}>
                    {viewModel.displayName.trim().slice(0, 1).toUpperCase()}
                  </span>
                </span>
              )}
            </div>
          </div>
          <p className={styles.greeting}>{viewModel.greeting}</p>
          <h1 className={styles.displayName}>{viewModel.displayName}.</h1>
          <p className={styles.householdName}>
            <span aria-hidden="true" className={styles.householdGlyph} />
            <span>{viewModel.householdName}</span>
          </p>
        </header>

        {/* Progress: Saturday until the week closes, when the streak is at risk. */}
        <StreakRiskSlot theme={theme === "dark" ? "dark" : "light"} />

        {viewModel.pushNotice && (
          <section
            aria-label="Push notification status"
            aria-live="polite"
            className={styles.pushNotice}
          >
            <div>
              <h2>{viewModel.pushNotice.heading}</h2>
              {viewModel.pushNotice.message && <p>{viewModel.pushNotice.message}</p>}
            </div>
            <button onClick={onPushAction} type="button">
              {viewModel.pushNotice.actionLabel}
            </button>
          </section>
        )}

        {(viewModel.refreshError || viewModel.actionError || viewModel.notificationCountError) && (
          <section className={styles.feedbackNotices}>
            {viewModel.refreshError && (
              <div role="alert">
                <p>{viewModel.refreshError}</p>
                <button onClick={onRetry} type="button">
                  Try again
                </button>
              </div>
            )}
            {viewModel.actionError && <p role="alert">{viewModel.actionError}</p>}
            {viewModel.notificationCountError && (
              <div role="alert">
                <p>{viewModel.notificationCountError}</p>
                <button onClick={onRetryNotificationCount} type="button">
                  Try again
                </button>
              </div>
            )}
          </section>
        )}

        {/* Only once loaded: before that, no chores yet would read as "nothing to do". */}
        {viewModel.status === "loaded" && !firstChore && (
          <>
            <section aria-label="Household weekly progress" className={styles.householdHero}>
              <span aria-hidden="true" className={styles.householdAmbient} />
              <p className={styles.heroEyebrow}>
                EVERYONE AT HOME&nbsp;&nbsp; / &nbsp;&nbsp;THIS WEEK
              </p>
              <div className={styles.heroMetric}>
                <span
                  className={styles.heroFigure}
                  data-digits={String(householdProgress).length}
                  data-testid="hero-figure"
                >
                  <span className={styles.heroValue}>{householdProgress}</span>
                  <span className={styles.heroPercent}>%</span>
                </span>
                <span
                  aria-label={`${householdProgress}% complete`}
                  className={styles.progressOrbit}
                  role="img"
                  style={ringStyle}
                >
                  <span aria-hidden="true" className={styles.orbitTrack} />
                  {householdProgress === 25 ? (
                    <span aria-hidden="true" className={styles.orbitProgress25} />
                  ) : (
                    <span aria-hidden="true" className={styles.orbitProgress} />
                  )}
                  <span className={styles.orbitCenter}>
                    <span aria-hidden="true" className={styles.orbitGlint} />
                  </span>
                </span>
              </div>
              <p className={styles.householdCompletion}>
                {viewModel.householdWeek.completedCount} of {viewModel.householdWeek.totalCount}{" "}
                chores completed
              </p>
              <div aria-hidden="true" className={styles.heroDivider} />
              <p className={styles.heroFootnote}>Small steps. A home in sync.</p>
            </section>

            <section aria-labelledby="personal-week-title" className={styles.personalWeek}>
              <p className={styles.personalEyebrow}>YOUR WEEK</p>
              <h2 className={styles.personalTitle} id="personal-week-title">
                {viewModel.personalWeek.title}
              </h2>
              <p className={styles.personalMessage}>{viewModel.personalWeek.message}</p>
              {viewModel.personalWeek.assignedCount > 0 && (
                <>
                  <div className={styles.personalProgressLabel}>
                    <span>
                      {viewModel.personalWeek.completedCount} of{" "}
                      {viewModel.personalWeek.assignedCount} completed
                    </span>
                    <span>{personalProgress}%</span>
                  </div>
                  <div
                    aria-label={`${personalProgress}% of assigned chores completed`}
                    className={styles.personalProgressTrack}
                    role="img"
                  >
                    <span style={{ width: `${personalProgress}%` }} />
                  </div>
                </>
              )}
              <dl className={styles.personalStats}>
                <div>
                  <dd>{statCount(viewModel.personalWeek.assignedCount)}</dd>
                  <dt>Assigned</dt>
                </div>
                <div>
                  <dd>{statCount(viewModel.personalWeek.completedCount)}</dd>
                  <dt>Completed</dt>
                </div>
                <div>
                  <dd>{statCount(viewModel.personalWeek.dueTodayCount)}</dd>
                  <dt>Due today</dt>
                </div>
                <div>
                  <dd
                    className={viewModel.personalWeek.overdueCount > 0 ? styles.overdueValue : ""}
                  >
                    {statCount(viewModel.personalWeek.overdueCount)}
                  </dd>
                  <dt>Overdue</dt>
                </div>
              </dl>
            </section>
            <QuestNudgeSlot theme={theme === "dark" ? "dark" : "light"} />
          </>
        )}

        {viewModel.status === "loading" && (
          <div aria-label="Loading home overview" className={styles.loadingState} role="status">
            <span />
            <span />
            <span />
          </div>
        )}

        {viewModel.status === "error" && (
          <div className={styles.errorState}>
            <p role="alert">{viewModel.errorMessage ?? "Unable to load your home overview."}</p>
            <button onClick={onRetry} type="button">
              Try again
            </button>
          </div>
        )}

        {viewModel.status === "loaded" && (
          <>
            {!firstChore && <MyWeeksRow className={styles.myWeeks} line={viewModel.myWeeks} />}
            {!firstChore && <ThanksTodaySlot />}
            <YoursTodaySection
              canAddChore={viewModel.basics?.canManage ?? false}
              firstChore={firstChore}
              handlers={{
                onComplete: (id, surface) => onCompleteChore(id, surface),
                onUndo: onUndoChore,
                onOpenActions: onOpenChoreActions,
                onOpenSteps,
                onCancelRequest,
                onAcceptRequest,
                onDeclineRequest,
              }}
              onAddChore={onAddChore}
              theme={theme}
              yours={viewModel.yoursToday}
            />
          </>
        )}

        {viewModel.status === "loaded" && !firstChore && (
          <>
            {viewModel.houseToday && (
              <HouseTodaySection
                house={viewModel.houseToday}
                onOpen={onOpenHouseChore}
                yoursToday={viewModel.yoursToday.items.some((item) => item.kind === "chore")}
              />
            )}
            {viewModel.jobsSummary && (
              <HouseholdJobsSection jobs={viewModel.jobsSummary} onOpen={onOpenHouseChore} />
            )}

            <section aria-labelledby="up-next-title" className={styles.upcomingSection}>
              <SectionHeading
                count={viewModel.upcomingChores.filter((chore) => !chore.skipped).length}
                countLabel="UPCOMING"
                id="up-next-title"
                title="Up next"
              />
              {upcomingGroups.length === 0 ? (
                <p className={styles.upcomingEmpty}>Nothing else is coming up this week.</p>
              ) : (
                <div className={styles.upcomingGroups}>
                  {upcomingGroups.map((group) => (
                    <div className={styles.upcomingList} key={group.dateLabel}>
                      <p className={styles.upcomingDate}>{group.dateLabel}</p>
                      {group.chores.map((chore, index) => (
                        <Fragment key={chore.id}>
                          <article
                            className={`${styles.upcomingItem} ${chore.skipped ? styles.skippedItem : ""}`}
                            data-occurrence-card={chore.id}
                            data-owner={
                              chore.owner ? (chore.owner.mine ? "mine" : "other") : undefined
                            }
                          >
                            <span aria-hidden="true" className={styles.timelineStop}>
                              <span className={styles.timelineStopCore} />
                            </span>
                            <div className={styles.upcomingCopy}>
                              <h3>{chore.title}</h3>
                              <p>
                                {chore.category}
                                {chore.owner && (
                                  <>
                                    <span aria-hidden="true"> · </span>
                                    <span
                                      className={styles.upcomingOwner}
                                      data-owner-mine={chore.owner.mine ? "" : undefined}
                                    >
                                      {chore.owner.label}
                                    </span>
                                  </>
                                )}
                                {chore.skipped && (
                                  <>
                                    <span aria-hidden="true"> · </span>
                                    <span className={styles.skippedLabel}>Skipped</span>
                                  </>
                                )}
                                {chore.movedFrom && (
                                  <>
                                    <span aria-hidden="true"> · </span>
                                    <span className={styles.movedHint}>{chore.movedFrom}</span>
                                  </>
                                )}
                              </p>
                              <CardChips
                                awayNote={chore.awayNote}
                                className={styles.upcomingChips}
                                onOpenSteps={onOpenSteps && (() => onOpenSteps(chore.id))}
                                steps={chore.steps}
                                title={chore.title}
                                weekChip={chore.weekChip}
                              />
                              <RequestNote
                                kind={chore.request?.noteKind}
                                label={chore.request?.noteLabel}
                              />
                              <WaitingChip label={chore.request?.waitingLabel} />
                            </div>
                            <time className={styles.upcomingTime}>{chore.timeLabel}</time>
                            {chore.hasActions && onOpenChoreActions && (
                              <OccurrenceMoreButton
                                className={styles.upcomingMoreButton}
                                onClick={() => onOpenChoreActions(chore.id)}
                                title={chore.title}
                              />
                            )}
                            {index < group.chores.length - 1 && (
                              <span aria-hidden="true" className={styles.timelineDivider} />
                            )}
                          </article>
                          {chore.feedback && (
                            <CardFeedbackMessage
                              className={styles.upcomingFeedback}
                              feedback={chore.feedback}
                              theme={theme}
                            />
                          )}
                        </Fragment>
                      ))}
                    </div>
                  ))}
                  <p className={styles.upcomingFootnote}>
                    That&apos;s what&apos;s coming up this week.
                  </p>
                </div>
              )}
            </section>
          </>
        )}
        {/* After what stands above it, or it would jump down the screen when that arrives. */}
        {viewModel.status !== "loading" && boardSection}
        {viewModel.boardError && (
          <section aria-label="Board" className={styles.feedbackNotices}>
            <div role="alert">
              <p>{viewModel.boardError}</p>
              <button onClick={onRetryBoard} type="button">
                Try again
              </button>
            </div>
          </section>
        )}
      </main>

      {undoToast && (
        <UndoToast
          key={undoToast.id}
          message={undoToast.message}
          onDismiss={undoToast.onDismiss}
          onUndo={undoToast.onUndo}
        />
      )}

      <BottomNav
        active={activeDestination === "home" ? "dashboard" : activeDestination}
        ariaLabel="Main"
        navigate={(destination) => onNavigate(destination === "dashboard" ? "home" : destination)}
        theme={theme}
      />
    </div>
  )
}
