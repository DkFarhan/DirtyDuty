"use client"

import { StartWithBasics } from "../start-with-basics"
import type { ReactNode } from "react"
import { CalendarDays } from "lucide-react"
import type { HomeNavigationDestination, HomeVisualTheme } from "./home-screen-view"
import { BottomNav } from "../bottom-nav"
import type { CardSurface } from "@/lib/household/card-feedback"
import { HeaderProgressRing } from "@/components/progress/header-ring"
import type { ThanksSummary } from "@/lib/progress/thanks"
import { thankedYouLine, thanksState } from "@/lib/progress/thanks"
import { useThanks } from "@/lib/progress/thanks-context"
import { useProgressEnabled } from "@/lib/progress/progress-context"
import { ThanksRow } from "@/components/progress/thanks/thanks-row"
import { ChoreCard, UndoToast, type YoursTodayHandlers } from "./home-today-sections"
import type { HomeYoursEntryViewModel } from "./home-screen-view"
import cardTokens from "./chore-card-tokens.module.css"
import homeStyles from "./home-today-sections.module.css"
import styles from "./my-chores-screen-view.module.css"

export type MyChoresTab = "upcoming" | "completed"
export type MyChoresViewStatus = "loading" | "loaded" | "error"
export type MyChoreCategoryIcon = 1 | 2 | 3 | 4 | 5 | 6

/** One of the viewer's chores or jobs as the Home chore card (Figma 525:73). */
export type MyChoreCardViewModel = Extract<HomeYoursEntryViewModel, { kind: "chore" }>

/** A Completed row (Figma 550:1033). */
export interface MyChoreCompletedViewModel {
  id: string
  title: string
  /** The chore's real category glyph. */
  categoryIcon: MyChoreCategoryIcon
  /** "Done 9:40 AM · Kitchen", "Done 10:57 AM · for Matthew", "Sam did it for you · 8:10 PM". */
  sub: string
  completing?: boolean
  /** Thanks on it (Progress phase 7): Thank / Thanked, or the thanks the viewer received. */
  thanks?: ThanksSummary | null
  thanksDetail?: string
}

/** Completed rows of one day: "Today", "Yesterday", "Tue, Dec 1" (household time). */
export interface MyChoresCompletedGroup {
  key: string
  label: string
  chores: MyChoreCompletedViewModel[]
}

export interface MyChoresViewModel {
  householdName: string
  status: MyChoresViewStatus
  errorMessage?: string
  refreshError?: string
  actionError?: string
  /** Every overdue chore, the oldest first. */
  attentionChores: MyChoreCardViewModel[]
  /** What isn't overdue. */
  upcomingChores: MyChoreCardViewModel[]
  completedHeading: string
  completedChores: MyChoreCompletedViewModel[]
  /** The same rows by day, newest first. */
  completedGroups?: MyChoresCompletedGroup[]
  completingIds: string[]
  /**
   * The header's Done counter: the viewer's done chores in the open Progress week (Home and
   * Progress show the same). Absent or null: the number of completed rows.
   */
  weekDoneCount?: number | null
  /** The Done count couldn't be refreshed after it may have changed: shows "—" until it is. */
  weekDoneUnavailable?: boolean
  /** "When needed" jobs on the viewer's turn. */
  householdJobs?: MyChoreCardViewModel[]
  flaggingIds?: string[]
  /** A household with no chores yet: "Start with the basics" instead of the empty states. */
  basics?: { canManage: boolean; adding: boolean; error: string | null } | null
}

export interface MyChoresScreenViewProps {
  theme: HomeVisualTheme
  tab: MyChoresTab
  viewModel: MyChoresViewModel
  activeDestination: HomeNavigationDestination
  onSelectTab: (tab: MyChoresTab) => void
  onCompleteChore: (choreId: string, surface?: CardSurface) => void
  /** Opens the move, skip and reassign sheet for one occurrence. */
  onOpenChoreActions?: (choreId: string, surface?: CardSurface) => void
  /** Opens a chore's checklist tick sheet (E12). */
  onOpenSteps?: (choreId: string, surface?: CardSurface) => void
  onRetry: () => void
  onNavigate: (destination: HomeNavigationDestination) => void
  /** "Requests for you" (E11), at the top of the page when there are open requests. */
  requestsSection?: ReactNode
  /** Cancels the viewer's own open request from their card. */
  onCancelRequest?: (requestId: string, choreId: string) => void
  /** "Add these 4" on the Start with the basics card. */
  onAddBasics?: () => void
  /** "I'll make my own": Quick create. */
  onMakeOwnChore?: () => void
  /** The household calendar (the button at the top right of the header). */
  onOpenCalendar?: () => void
  /** "Marked done · Undo" after "I did it": Home's toast, for the person who tapped. */
  undoToast?: { id: string; message: string; onUndo: () => void; onDismiss: () => void } | null
}

/** A Completed row (Figma 550:1033): the category tile, what and when, and its thanks. */
function CompletedRow({
  chore,
  theme,
}: {
  chore: MyChoreCompletedViewModel
  theme: HomeVisualTheme
}) {
  const progressEnabled = useProgressEnabled()
  const thanks = useThanks()
  const summary = progressEnabled ? thanks.resolve(chore.thanks ?? null) : null
  const received = summary && thanksState(summary, thanks.viewerId) === "received"
  return (
    <li
      className={`${homeStyles.row} ${styles.completedRow}`}
      data-chore-id={chore.id}
      id={`assignment-${chore.id}`}
    >
      <span aria-hidden="true" className={styles.completedTile}>
        <span
          className={`${styles.completedGlyph} ${styles[`category${chore.categoryIcon}`]}`}
          data-theme={theme}
        />
      </span>
      <span className={styles.completedText}>
        <span className={styles.completedTitle}>{chore.title}</span>
        <span className={styles.completedSub}>{chore.sub}</span>
        {received && summary && (
          <span className={styles.completedNote}>{thankedYouLine(summary)}</span>
        )}
      </span>
      {/* Thanks belong to Progress: shown only when the household has it on. */}
      {progressEnabled && (
        <ThanksRow
          className={styles.completedThanks}
          detail={chore.thanksDetail ?? chore.title}
          summary={chore.thanks}
          variant="completed"
        />
      )}
    </li>
  )
}

function EmptyState({ tab }: { tab: MyChoresTab }) {
  const completed = tab === "completed"
  return (
    <>
      <section
        aria-label={completed ? "No completed chores" : "No upcoming chores"}
        className={styles.emptyPanel}
      >
        <span aria-hidden="true" className={styles.emptyRoundel} data-state={tab} />
        <span aria-hidden="true" className={styles.emptyIcon} data-state={tab} />
        <h2>{completed ? "A fresh start." : "All caught up."}</h2>
        <p>
          {completed ? "Completed chores will appear here." : "No upcoming chores assigned to you."}
        </p>
      </section>
      <p className={styles.stateFootnote}>
        {completed
          ? "Your completed chore history begins here."
          : "No chores waiting. Enjoy the breathing room."}
      </p>
    </>
  )
}

function ErrorState({ message, onRetry }: { message: string; onRetry: () => void }) {
  return (
    <>
      <section aria-label="Chore load failed" className={styles.errorPanel}>
        <span aria-hidden="true" className={styles.errorRoundel} />
        <span aria-hidden="true" className={styles.errorIcon} />
        <h2>We couldn&apos;t load your chores.</h2>
        <p role="alert">{message}</p>
        <button onClick={onRetry} type="button">
          Try again
        </button>
      </section>
      <p className={styles.stateFootnote}>The rest of DirtyDuty is still accessible.</p>
    </>
  )
}

function LoadingState() {
  return (
    <div aria-label="Loading my chores" className={styles.loadingState} role="status">
      <span />
      <span />
      <span />
    </div>
  )
}

export function MyChoresScreenView({
  theme,
  tab,
  viewModel,
  activeDestination,
  onSelectTab,
  onCompleteChore,
  onOpenChoreActions,
  onOpenSteps,
  onRetry,
  onNavigate,
  requestsSection,
  onCancelRequest,
  onAddBasics,
  onMakeOwnChore,
  onOpenCalendar,
  undoToast,
}: MyChoresScreenViewProps) {
  const basics = viewModel.basics ? (
    <div className={styles.basics}>
      <StartWithBasics
        adding={viewModel.basics.adding}
        canManage={viewModel.basics.canManage}
        error={viewModel.basics.error}
        onAdd={onAddBasics}
        onMakeOwn={onMakeOwnChore}
      />
    </div>
  ) : null
  const jobs = viewModel.householdJobs ?? []
  const attention = viewModel.attentionChores
  const upcomingCount = viewModel.upcomingChores.length + attention.length + jobs.length
  const handlers: YoursTodayHandlers = {
    onComplete: (id, surface) => onCompleteChore(id, surface),
    onOpenActions: onOpenChoreActions && ((id, surface) => onOpenChoreActions(id, surface)),
    onOpenSteps: onOpenSteps && ((id, surface) => onOpenSteps(id, surface)),
    onCancelRequest,
  }
  const completedGroups = viewModel.completedGroups ?? [
    { key: "all", label: "", chores: viewModel.completedChores },
  ]
  const completedCount = viewModel.completedChores.length
  const hasLoaded = viewModel.status === "loaded"
  const scheduledCount = viewModel.upcomingChores.length + attention.length

  return (
    <div
      className={`${styles.screen} ${theme === "dark" ? styles.darkTheme : styles.lightTheme} ${
        theme === "dark" ? cardTokens.dark : cardTokens.light
      }`}
      data-preview-theme={theme}
      data-preview-tab={tab}
    >
      <main
        aria-busy={viewModel.status === "loading"}
        className={styles.scrollContent}
        data-scroll-container
      >
        <span aria-hidden="true" className={styles.headerPlane} />
        <span aria-hidden="true" className={styles.headerBloom} data-tab={tab} />
        <span aria-hidden="true" className={styles.headerFade} />
        <div className={styles.content}>
          <header className={styles.header}>
            <HeaderProgressRing />
            {onOpenCalendar && (
              <button
                aria-label="Open the household calendar"
                className={styles.calendarButton}
                onClick={onOpenCalendar}
                type="button"
              >
                <CalendarDays aria-hidden="true" size={21} strokeWidth={1.8} />
              </button>
            )}
            <p className={styles.eyebrow}>
              YOUR ROUTINE&nbsp; / &nbsp;{viewModel.householdName.toUpperCase()}
            </p>
            <h1>My chores.</h1>
            <p className={styles.subtitle}>A little more room to breathe.</p>
            <div aria-label="Chore totals" className={styles.counters}>
              <div className={styles.upcomingCounter}>
                <span className={styles.upcomingNumber}>{hasLoaded ? upcomingCount : "—"}</span>
                <span className={styles.upcomingCounterLabel}>UPCOMING</span>
              </div>
              <span aria-hidden="true" className={styles.counterDivider} />
              <div className={styles.completedCounter}>
                <span className={styles.completedNumber}>
                  {hasLoaded && !viewModel.weekDoneUnavailable
                    ? (viewModel.weekDoneCount ?? completedCount)
                    : "—"}
                </span>
                <span className={styles.completedCounterLabel}>DONE</span>
              </div>
            </div>
          </header>

          <div className={styles.requestsCard}>{requestsSection}</div>

          <div aria-label="Chore lists" className={styles.tabs} role="tablist">
            {(["upcoming", "completed"] as const).map((value) => (
              <button
                aria-selected={tab === value}
                className={`${styles.tab} ${tab === value ? styles.selectedTab : ""}`}
                id={`my-chores-tab-${value}`}
                key={value}
                onClick={() => onSelectTab(value)}
                role="tab"
                type="button"
              >
                {value === "upcoming" ? "Upcoming" : "Completed"}
              </button>
            ))}
          </div>

          <div
            aria-labelledby={`my-chores-tab-${tab}`}
            className={styles.tabPanel}
            id={`my-chores-panel-${tab}`}
            role="tabpanel"
          >
            {viewModel.status === "loading" && <LoadingState />}

            {viewModel.status === "error" && (
              <ErrorState
                message={
                  viewModel.errorMessage ??
                  "Your list is temporarily unavailable. Please try again."
                }
                onRetry={onRetry}
              />
            )}

            {viewModel.status === "loaded" && (
              <>
                {viewModel.refreshError && (
                  <div className={styles.refreshError}>
                    <p role="alert">{viewModel.refreshError}</p>
                    <button onClick={onRetry} type="button">
                      Retry
                    </button>
                  </div>
                )}
                {viewModel.actionError && (
                  <div className={styles.refreshError} role="alert">
                    <p>{viewModel.actionError}</p>
                  </div>
                )}

                {tab === "upcoming" && (
                  <>
                    {jobs.length > 0 && (
                      <section
                        aria-labelledby="household-jobs-title"
                        className={styles.jobsSection}
                      >
                        <div className={styles.upNextHeading}>
                          <h2 id="household-jobs-title">Household jobs</h2>
                          <span>{jobs.length} YOUR TURN</span>
                        </div>
                        <div className={`${styles.jobList} ${styles.cards}`}>
                          {jobs.map((job) => (
                            <ChoreCard
                              anchored
                              entry={job}
                              handlers={handlers}
                              key={job.id}
                              theme={theme}
                            />
                          ))}
                        </div>
                      </section>
                    )}
                    {scheduledCount === 0 && jobs.length === 0 ? (
                      (basics ?? <EmptyState tab="upcoming" />)
                    ) : scheduledCount === 0 ? null : (
                      <>
                        {attention.length > 0 && (
                          <section
                            aria-labelledby="needs-attention-title"
                            className={styles.attentionSection}
                          >
                            <div className={styles.attentionHeading}>
                              <h2 id="needs-attention-title">
                                {String(attention.length).padStart(2, "0")}&nbsp; / &nbsp;NEEDS
                                ATTENTION
                              </h2>
                              <span>{attention.length} OVERDUE</span>
                            </div>
                            <div className={styles.cards}>
                              {attention.map((chore) => (
                                <ChoreCard
                                  anchored
                                  entry={chore}
                                  handlers={handlers}
                                  key={chore.id}
                                  theme={theme}
                                />
                              ))}
                            </div>
                          </section>
                        )}
                        {viewModel.upcomingChores.length > 0 && (
                          <section aria-labelledby="up-next-title" className={styles.upNextSection}>
                            <div className={styles.upNextHeading}>
                              <h2 id="up-next-title">Up next</h2>
                              <span>{viewModel.upcomingChores.length} MORE ON YOUR LIST</span>
                            </div>
                            <div className={`${styles.upcomingList} ${styles.cards}`}>
                              {viewModel.upcomingChores.map((chore) => (
                                <ChoreCard
                                  anchored
                                  entry={chore}
                                  handlers={handlers}
                                  key={chore.id}
                                  theme={theme}
                                />
                              ))}
                            </div>
                          </section>
                        )}
                        <p className={styles.upcomingFootnote}>
                          That&apos;s everything currently on your list.
                        </p>
                      </>
                    )}
                  </>
                )}

                {tab === "completed" &&
                  (completedCount === 0 ? (
                    (basics ?? <EmptyState tab="completed" />)
                  ) : (
                    <section
                      aria-labelledby="recent-wins-title"
                      className={styles.completedSection}
                    >
                      <p className={styles.completedEyebrow}>YOUR RECENT WINS</p>
                      <h2 id="recent-wins-title">{viewModel.completedHeading}</h2>
                      <div className={`${styles.completedList} ${styles.cards}`}>
                        {completedGroups.map((group) => (
                          <section
                            aria-label={group.label || undefined}
                            className={styles.completedGroup}
                            key={group.key}
                          >
                            {group.label && <h3 className={styles.completedDay}>{group.label}</h3>}
                            <ul className={`${homeStyles.rows} ${styles.completedRows}`}>
                              {group.chores.map((chore) => (
                                <CompletedRow chore={chore} key={chore.id} theme={theme} />
                              ))}
                            </ul>
                          </section>
                        ))}
                      </div>
                      <div className={styles.completedFootnote}>
                        <span
                          aria-hidden="true"
                          className={styles.completedStar}
                          data-theme={theme}
                        />
                        <p>Small wins add up.</p>
                      </div>
                    </section>
                  ))}
              </>
            )}
          </div>
        </div>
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
