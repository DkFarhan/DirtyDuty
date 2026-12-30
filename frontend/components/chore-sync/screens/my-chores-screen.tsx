"use client"

import { useCallback, useEffect, useRef, useState } from "react"
import { useRetryOnReturn } from "@/lib/use-retry-on-return"
import { useClearErrorOnReconnect } from "@/lib/household/use-clear-error-on-reconnect"
import { useProgressMoments } from "@/lib/progress/moments-context"
import { useProgress } from "@/lib/progress/progress-context"
import { useChoreSync } from "@/lib/chore-sync/store"
import { ApiError } from "@/lib/auth/api"
import { choreApi, type AssignmentDTO } from "@/lib/household/chores"
import { useHouseholds } from "@/lib/household/household-context"
import { householdChoreResource, useDataSync } from "@/lib/data-sync/data-sync-context"
import { optimisticAssignmentCompletion } from "@/lib/household/assignment-state"
import { openProgressWeek } from "@/lib/progress/open-week"
import {
  cardFeedback,
  CONFIRMATION_MS,
  type CardFeedback,
  type CardSurface,
} from "@/lib/household/card-feedback"
import { openDeadlines } from "@/lib/household/needs-doing"
import { useDeadlineClock } from "@/lib/use-deadline-clock"
import { isHouseholdJob } from "@/lib/household/household-jobs"
import { undoToastMessage } from "@/lib/household/credits"
import {
  optimisticOccurrence,
  runOccurrenceAction,
  type OccurrenceAction,
} from "@/lib/household/occurrence-actions"
import { OccurrenceActionSheet } from "../occurrence-action-sheet"
import { useChoreSteps } from "../use-chore-steps"
import { useStartWithBasics } from "../use-start-with-basics"
import { RequestsCard } from "../requests/requests-card"
import { useChoreRequests } from "../requests/use-chore-requests"
import { MyChoresScreenView, type MyChoresTab } from "../redesign/my-chores-screen-view"
import { createMyChoresApplicationViewModel } from "../redesign/my-chores-application-adapter"
import type { HomeNavigationDestination, HomeVisualTheme } from "../redesign/home-screen-view"

export function MyChoresScreen({ theme = "dark" }: { theme?: HomeVisualTheme }) {
  const { state, navigate, openChoreHistory } = useChoreSync()
  const { activeHousehold: household } = useHouseholds()
  const progressMoments = useProgressMoments()
  const { refresh: refreshProgress } = useProgress()
  const [tab, setTab] = useState<MyChoresTab>("upcoming")
  const [upcoming, setUpcoming] = useState<AssignmentDTO[]>([])
  const [completed, setCompleted] = useState<AssignmentDTO[]>([])
  const [status, setStatus] = useState<"loading" | "loaded" | "error">("loading")
  const [error, setError] = useState<string | null>(null)
  const [refreshError, setRefreshError] = useState<string | null>(null)
  const [cardFeedbackState, setCardFeedback] = useState<CardFeedback | null>(null)
  useClearErrorOnReconnect(cardFeedbackState, setCardFeedback)
  const [completingIds, setCompletingIds] = useState<Set<string>>(() => new Set())
  const [targetAssignmentId, setTargetAssignmentId] = useState<string | null>(null)
  const [actionTargetId, setActionTargetId] = useState<string | null>(null)
  const [actionSurface, setActionSurface] = useState<CardSurface>("card")
  // "Marked done · Undo" for six seconds after "I did it" (Home's toast). It belongs to exactly one
  // completion: the newest tap that succeeded, in the household on screen. It stays while its Undo
  // is in flight, comes back (for six more seconds) if that Undo fails while it is still the
  // newest, and goes when that completion is undone or the household changes. Completed rows have
  // no Undo of their own, so a newer completion's toast is never replaced by an older one's.
  const [undoToast, setUndoToast] = useState<UndoToastState | null>(null)
  const dismissUndoToast = useCallback(() => setUndoToast(null), [])
  // Every "I did it" tap gets the next number; the toast shown is the highest one published.
  const lastTap = useRef(0)
  const publishedTap = useRef(0)
  const requestSequence = useRef(0)
  const loadedHouseholdId = useRef<string | null>(null)
  // The household on screen now, for work that resumes after an await (a household switch while
  // Undo is in flight must not start the old household's loaders).
  const activeHouseholdId = useRef<string | null>(household?.id ?? null)
  useEffect(() => {
    activeHouseholdId.current = household?.id ?? null
  }, [household])
  // Another household (or back to this one): an earlier household's Undo offer is stale.
  const shownHouseholdId = household?.id ?? null
  useEffect(() => {
    setUndoToast(null)
  }, [shownHouseholdId])
  const upcomingRef = useRef<AssignmentDTO[]>([])
  const completedRef = useRef<AssignmentDTO[]>([])
  /** The server's order of the to-do list, so that a chore that couldn't be saved goes back to it. */
  const listOrder = useRef<string[]>([])
  const pendingCompletionIds = useRef(new Set<string>())
  const pendingCompletions = useRef(
    new Map<
      string,
      {
        householdId: string
        assignmentId: string
        previous: AssignmentDTO
        serverConfirmed: boolean
      }
    >(),
  )
  const choreResource = household
    ? householdChoreResource(household.id)
    : "household:none:chores-and-assignments"
  const { revision, invalidate, claim, release } = useDataSync(choreResource)
  const [hasChores, setHasChores] = useState<boolean | null>(null)
  // The Done counter: the viewer's open Progress week, the same number as Home and Progress. It
  // loads on its own (not with the lists), so nothing that discards a list load leaves it stale.
  const [weekDone, setWeekDone] = useState<number | null>(null)
  // The count shown may no longer be right (a completion is waiting for the server's figure, or a
  // refresh failed): show it as "—" until a status refresh returns. Never computed here.
  const [weekDoneUnavailable, setWeekDoneUnavailable] = useState(false)
  /** The last status refresh failed: the count, and whether there are chores, wait for the next. */
  const [statusFailed, setStatusFailed] = useState(false)
  const statusSequence = useRef(0)
  const statusHouseholdId = useRef<string | null>(null)
  // Whether a server count has been shown; until then a failed load falls back to the rows.
  const weekDoneShown = useRef(false)
  const basics = useStartWithBasics("my-chores")

  /** Whether the household has chores, and the viewer's Done this Progress week. */
  const refreshStatus = useCallback(async () => {
    if (!household) return
    const requestId = ++statusSequence.current
    if (statusHouseholdId.current !== household.id) {
      statusHouseholdId.current = household.id
      weekDoneShown.current = false
      setWeekDone(null)
      setWeekDoneUnavailable(false)
    }
    try {
      const choreStatus = await choreApi.status(household.id)
      if (requestId !== statusSequence.current) return
      setHasChores(choreStatus.hasChores)
      const count = choreStatus.personalWeek?.completedCount ?? null
      weekDoneShown.current = count !== null
      setWeekDone(count)
      setWeekDoneUnavailable(false)
      setStatusFailed(false)
    } catch {
      if (requestId !== statusSequence.current) return
      setStatusFailed(true)
      // Only decides whether "Start with the basics" shows; never blocks the list.
      setHasChores(null)
      // A count already shown may be stale (a completion, a new week): don't leave it standing.
      if (weekDoneShown.current) setWeekDoneUnavailable(true)
    }
  }, [household])

  const loadChores = useCallback(async () => {
    if (!household) {
      requestSequence.current += 1
      loadedHouseholdId.current = null
      upcomingRef.current = []
      completedRef.current = []
      setUpcoming([])
      setCompleted([])
      setError("Your household could not be found.")
      setStatus("error")
      return
    }
    const requestId = ++requestSequence.current
    const hasCurrentData = loadedHouseholdId.current === household.id
    if (!hasCurrentData) setStatus("loading")
    try {
      const [nextUpcoming, nextCompleted] = await Promise.all([
        choreApi.myChores(household.id, "UPCOMING"),
        choreApi.myChores(household.id, "COMPLETED"),
      ])
      if (requestId !== requestSequence.current) return
      let reconciledUpcoming = nextUpcoming
      let reconciledCompleted = nextCompleted
      for (const pending of pendingCompletions.current.values()) {
        if (pending.householdId !== household.id) continue
        const confirmed = reconciledCompleted.find(
          (assignment) => assignment.id === pending.assignmentId,
        )
        if (confirmed?.status === "COMPLETED") {
          pending.serverConfirmed = true
          continue
        }
        const previous =
          reconciledUpcoming.find((assignment) => assignment.id === pending.assignmentId) ??
          pending.previous
        reconciledUpcoming = reconciledUpcoming.filter(
          (assignment) => assignment.id !== pending.assignmentId,
        )
        reconciledCompleted = [
          ...reconciledCompleted.filter((assignment) => assignment.id !== pending.assignmentId),
          optimisticAssignmentCompletion(previous),
        ]
      }
      listOrder.current = nextUpcoming.map(({ id }) => id)
      upcomingRef.current = reconciledUpcoming
      completedRef.current = reconciledCompleted
      loadedHouseholdId.current = household.id
      setUpcoming(reconciledUpcoming)
      setCompleted(reconciledCompleted)
      setError(null)
      setRefreshError(null)
      setStatus("loaded")
    } catch (cause) {
      if (requestId !== requestSequence.current) return
      const message =
        cause instanceof ApiError ? cause.message : "Unable to load your chores. Please try again."
      if (hasCurrentData) {
        setRefreshError(
          cause instanceof ApiError
            ? cause.message
            : "Unable to refresh your chores. Please try again.",
        )
        return
      }
      setError(message)
      setStatus("error")
    }
  }, [household])

  useEffect(() => {
    void loadChores()
    return () => {
      requestSequence.current += 1
    }
  }, [loadChores, revision])

  useEffect(() => {
    void refreshStatus()
    return () => {
      statusSequence.current += 1
    }
  }, [refreshStatus, revision])

  useRetryOnReturn(status === "error" || refreshError !== null, loadChores)
  useRetryOnReturn(statusFailed, refreshStatus)

  // The open Progress week changes at Monday noon in the household's zone, and the count can move
  // while the screen is in the background: refresh then too.
  useEffect(() => {
    if (!household) return
    let week = openProgressWeek(household.timezone)
    const timer = window.setInterval(() => {
      const next = openProgressWeek(household.timezone)
      if (next === week) return
      week = next
      void refreshStatus()
    }, 60_000)
    const onVisible = () => {
      if (document.visibilityState === "visible") void refreshStatus()
    }
    window.addEventListener("focus", onVisible)
    document.addEventListener("visibilitychange", onVisible)
    return () => {
      window.clearInterval(timer)
      window.removeEventListener("focus", onVisible)
      document.removeEventListener("visibilitychange", onVisible)
    }
  }, [household, refreshStatus])

  useEffect(() => {
    setTargetAssignmentId(new URLSearchParams(window.location.search).get("assignmentId"))
  }, [])

  const hasCurrentHouseholdData = !household || loadedHouseholdId.current === household.id
  const visibleStatus =
    household && !hasCurrentHouseholdData && status !== "error" ? "loading" : status

  useEffect(() => {
    if (visibleStatus !== "loaded" || !targetAssignmentId) return
    if (upcoming.some((assignment) => assignment.id === targetAssignmentId)) {
      setTab("upcoming")
    } else if (completed.some((assignment) => assignment.id === targetAssignmentId)) {
      setTab("completed")
    }
  }, [completed, targetAssignmentId, upcoming, visibleStatus])

  const completeAssignment = async (
    assignmentId: string,
    surface: CardSurface = "card",
    creditedUserIds?: string[],
  ) => {
    if (!household) return
    const operationKey = `${household.id}:${assignmentId}`
    if (pendingCompletionIds.current.has(operationKey) || !claim(assignmentId)) return
    const previous = upcomingRef.current.find((assignment) => assignment.id === assignmentId)
    if (!previous || previous.status !== "PENDING" || !previous.canComplete) {
      release(assignmentId)
      return
    }
    const tap = ++lastTap.current
    // Progress: "+N" rises from the button at once (nothing happens with Progress off).
    progressMoments.completionStarted(previous)
    const optimistic = optimisticAssignmentCompletion(previous)
    pendingCompletionIds.current.add(operationKey)
    pendingCompletions.current.set(operationKey, {
      householdId: household.id,
      assignmentId,
      previous,
      serverConfirmed: false,
    })
    requestSequence.current += 1
    const nextUpcoming = upcomingRef.current.filter((assignment) => assignment.id !== assignmentId)
    const nextCompleted = [
      ...completedRef.current.filter((assignment) => assignment.id !== assignmentId),
      optimistic,
    ]
    upcomingRef.current = nextUpcoming
    completedRef.current = nextCompleted
    setUpcoming(nextUpcoming)
    setCompleted(nextCompleted)
    setCompletingIds((current) => new Set(current).add(operationKey))
    setCardFeedback(null)
    try {
      const confirmed = await choreApi.complete(household.id, assignmentId, creditedUserIds)
      requestSequence.current += 1
      progressMoments.completionConfirmed(confirmed)
      // Only the person who tapped may undo (the server says so in canUndo), as on Home. Only the
      // newest tap so far gets the toast (answers can land out of order), and only while its
      // household is on screen.
      if (
        confirmed.actions?.canUndo &&
        activeHouseholdId.current === household.id &&
        tap > publishedTap.current
      ) {
        publishedTap.current = tap
        setUndoToast({ id: assignmentId, householdId: household.id, tap, surface, attempt: 0 })
      }
      if (statusHouseholdId.current === household.id) {
        // Whether and where it counts is the server's call: show DONE as updating and ask again.
        // The new request supersedes any in flight, so an older snapshot can't land after it.
        if (weekDoneShown.current) setWeekDoneUnavailable(true)
        void refreshStatus()
      }
      if (loadedHouseholdId.current === household.id) {
        const reconciledUpcoming = upcomingRef.current.filter(
          (assignment) => assignment.id !== assignmentId,
        )
        const reconciledCompleted = [
          ...completedRef.current.filter((assignment) => assignment.id !== assignmentId),
          confirmed,
        ]
        upcomingRef.current = reconciledUpcoming
        completedRef.current = reconciledCompleted
        setUpcoming(reconciledUpcoming)
        setCompleted(reconciledCompleted)
      }
      pendingCompletions.current.delete(operationKey)
      invalidate()
    } catch (cause) {
      requestSequence.current += 1
      // Rolled back: a retry may show the "+N" float again.
      progressMoments.completionFailed(previous)
      const pending = pendingCompletions.current.get(operationKey)
      if (pending && !pending.serverConfirmed && loadedHouseholdId.current === household.id) {
        // Back where it was, not at the end, where an overdue chore would seem to be gone.
        const others = upcomingRef.current.filter((assignment) => assignment.id !== assignmentId)
        const place = listOrder.current.indexOf(assignmentId)
        const next = others.findIndex(({ id }) => listOrder.current.indexOf(id) > place)
        const at = place < 0 || next < 0 ? others.length : next
        const rolledBackUpcoming = [...others.slice(0, at), pending.previous, ...others.slice(at)]
        const rolledBackCompleted = completedRef.current.filter(
          (assignment) => assignment.id !== assignmentId,
        )
        upcomingRef.current = rolledBackUpcoming
        completedRef.current = rolledBackCompleted
        setUpcoming(rolledBackUpcoming)
        setCompleted(rolledBackCompleted)
      }
      pendingCompletions.current.delete(operationKey)
      if (loadedHouseholdId.current === household.id) {
        setCardFeedback(
          cardFeedback(
            previous,
            cause instanceof ApiError
              ? cause.message
              : "Unable to complete this chore. Please try again.",
            "error",
            surface,
          ),
        )
      }
      invalidate()
    } finally {
      pendingCompletionIds.current.delete(operationKey)
      release(assignmentId)
      setCompletingIds((current) => {
        const next = new Set(current)
        next.delete(operationKey)
        return next
      })
    }
  }

  /**
   * Undo "I did it", as on Home: the server puts the chore back as it was (everyone's credits,
   * points, quests and medals, and the turn), then the lists reload, since an "After it's done" or
   * "When needed" chore's next copy goes.
   */
  const uncompleteAssignment = async (toast: UndoToastState) => {
    const { id: assignmentId, surface, tap } = toast
    if (!household || loadedHouseholdId.current !== household.id) return
    const operation = `undo:${assignmentId}`
    const previous = completedRef.current.find((assignment) => assignment.id === assignmentId)
    if (!previous || !claim(operation)) return
    const householdId = household.id
    setCardFeedback(null)
    try {
      await choreApi.uncomplete(householdId, assignmentId)
      // Undone: this completion's toast goes (not a later completion's of the same chore).
      setUndoToast((current) => (current?.tap === tap ? null : current))
      // Another household is on screen now: its own loads stand; this one's are stale.
      if (activeHouseholdId.current !== householdId) return
      requestSequence.current += 1
      if (statusHouseholdId.current === household.id && weekDoneShown.current) {
        setWeekDoneUnavailable(true)
      }
      refreshProgress()
      invalidate()
      void loadChores()
      void refreshStatus()
    } catch (cause) {
      if (activeHouseholdId.current !== householdId) return
      // Keep a way to try again while this is still the newest completion: the toast comes back
      // with a fresh six seconds. A newer completion's toast stays instead (its Undo is the only
      // one it has); the error below still shows.
      setUndoToast((current) => {
        const stillNewest = current ? current.tap === tap : publishedTap.current === tap
        if (!stillNewest) return current
        return { ...toast, attempt: (current?.attempt ?? toast.attempt) + 1 }
      })
      if (loadedHouseholdId.current === householdId) {
        setCardFeedback(
          cardFeedback(
            previous,
            cause instanceof ApiError ? cause.message : "Unable to undo this. Please try again.",
            "error",
            surface,
          ),
        )
      }
      invalidate()
    } finally {
      release(operation)
    }
  }

  /**
   * Moves, skips or reassigns one occurrence optimistically. A skipped day, or one given to
   * someone else, leaves this to-do list; a failure puts it back where it was with an error.
   */
  const performOccurrenceAction = async (
    assignmentId: string,
    action: OccurrenceAction,
    surface: CardSurface = "card",
  ) => {
    if (!household || loadedHouseholdId.current !== household.id) return
    const operation = `occurrence:${assignmentId}`
    const index = upcomingRef.current.findIndex((assignment) => assignment.id === assignmentId)
    const previous = upcomingRef.current[index]
    if (!previous || !claim(operation)) return
    const viewerId = state.currentUser.id
    // A household job stays listed for everyone in its rotation, whoever's turn it is.
    const stillListed = (assignment: AssignmentDTO) =>
      assignment.status !== "SKIPPED" &&
      (isHouseholdJob(assignment) ||
        assignment.assignees.some((assignee) => assignee.userId === viewerId))
    const apply = (next: AssignmentDTO, fallbackIndex: number) => {
      if (loadedHouseholdId.current !== household.id) return
      const without = upcomingRef.current.filter((assignment) => assignment.id !== assignmentId)
      const list = stillListed(next)
        ? [
            ...without.slice(0, Math.min(fallbackIndex, without.length)),
            next,
            ...without.slice(Math.min(fallbackIndex, without.length)),
          ]
        : without
      upcomingRef.current = list
      setUpcoming(list)
    }
    requestSequence.current += 1
    apply(optimisticOccurrence(previous, action, household.timezone, viewerId), index)
    setCardFeedback(null)
    try {
      const confirmed = await runOccurrenceAction(household.id, assignmentId, action)
      requestSequence.current += 1
      apply(confirmed, index)
      invalidate()
    } catch (cause) {
      requestSequence.current += 1
      apply(previous, index)
      if (loadedHouseholdId.current === household.id) {
        setCardFeedback(
          cardFeedback(
            previous,
            cause instanceof ApiError
              ? cause.message
              : "Unable to update this chore. Please try again.",
            "error",
            surface,
          ),
        )
      }
      invalidate()
    } finally {
      release(operation)
    }
  }
  // Confirmations clear themselves; errors stay until the next action.
  useEffect(() => {
    if (cardFeedbackState?.tone !== "success") return
    const timer = window.setTimeout(() => setCardFeedback(null), CONFIRMATION_MS)
    return () => window.clearTimeout(timer)
  }, [cardFeedbackState])

  const actionTarget = upcoming.find((assignment) => assignment.id === actionTargetId) ?? null
  // Never another household's toast, even for the render before the reset above runs.
  const undoToastTarget =
    undoToast && undoToast.householdId === household?.id
      ? (completed.find((assignment) => assignment.id === undoToast.id) ?? null)
      : null

  // Checklists (E12): the tick sheet, and "Mark done anyway?" before completing with steps left.
  const choreSteps = useChoreSteps({
    householdId: household?.id ?? null,
    householdTimezone: household?.timezone ?? "UTC",
    viewer: { userId: state.currentUser.id, displayName: state.currentUser.name },
    theme: theme === "dark" ? "dark" : "light",
    find: (id) =>
      upcomingRef.current.find((assignment) => assignment.id === id) ??
      completedRef.current.find((assignment) => assignment.id === id) ??
      null,
    apply: (next) => {
      if (!upcomingRef.current.some((assignment) => assignment.id === next.id)) return
      requestSequence.current += 1
      upcomingRef.current = upcomingRef.current.map((assignment) =>
        assignment.id === next.id ? next : assignment,
      )
      setUpcoming(upcomingRef.current)
    },
    complete: (id, surface, creditedUserIds) =>
      void completeAssignment(id, surface, creditedUserIds),
    isCompleting: (id) => (household ? completingIds.has(`${household.id}:${id}`) : false),
  })

  // Hand-off and swap requests (E11): the card at the top, and Cancel request on my own cards.
  const requests = useChoreRequests(household?.id ?? null, household?.timezone ?? "UTC")
  const cancelRequest = async (requestId: string, choreId: string, surface: CardSurface) => {
    const assignment = upcomingRef.current.find((item) => item.id === choreId)
    const failure = await requests.cancel(requestId)
    if (assignment) {
      setCardFeedback(
        cardFeedback(
          assignment,
          failure ?? "Request cancelled. It's still yours.",
          failure ? "error" : "success",
          surface,
        ),
      )
    }
  }

  const displayed = tab === "upcoming" ? upcoming : completed

  useEffect(() => {
    if (visibleStatus !== "loaded" || !targetAssignmentId) return
    document.getElementById(`assignment-${targetAssignmentId}`)?.scrollIntoView?.({
      behavior: "smooth",
      block: "center",
    })
  }, [displayed, targetAssignmentId, visibleStatus])

  // A chore turns Overdue the moment its deadline passes, and a new day begins at midnight, while the screen stays open.
  useDeadlineClock(openDeadlines(upcoming), household?.timezone ?? "UTC")
  const viewModel = createMyChoresApplicationViewModel({
    hasChores,
    weekDone,
    weekDoneUnavailable,
    basics: { canManage: basics.canManage, adding: basics.adding, error: basics.error },
    upcoming,
    completed,
    currentUserId: state.currentUser.id,
    householdName: household?.name ?? "Your household",
    householdTimezone: household?.timezone ?? "UTC",
    householdId: household?.id ?? null,
    completingIds,
    currentUserName: state.currentUser.name,
    status: visibleStatus,
    errorMessage: error,
    refreshError,
    actionError: null,
    cardFeedback: cardFeedbackState,
  })
  const onNavigate = (destination: HomeNavigationDestination) =>
    navigate(destination === "home" ? "dashboard" : destination)
  return (
    <>
      <MyChoresScreenView
        activeDestination="my-chores"
        onCompleteChore={(id, surface) => choreSteps.requestComplete(id, surface)}
        onOpenSteps={(id, surface) => choreSteps.openSteps(id, surface)}
        onOpenChoreActions={(id, surface = "card") => {
          setActionSurface(surface)
          setActionTargetId(id)
        }}
        onCancelRequest={(requestId, choreId) => void cancelRequest(requestId, choreId, "card")}
        requestsSection={
          <RequestsCard
            busyId={requests.busyId}
            feedback={requests.feedback}
            items={requests.items}
            onAccept={requests.accept}
            onDecline={requests.decline}
            theme={theme === "dark" ? "dark" : "light"}
          />
        }
        onNavigate={onNavigate}
        onRetry={() => {
          void loadChores()
          void refreshStatus()
        }}
        onAddBasics={() => void basics.add()}
        onMakeOwnChore={basics.makeOwn}
        onOpenCalendar={() => navigate("calendar")}
        onSelectTab={setTab}
        tab={tab}
        theme={theme}
        undoToast={
          undoToastTarget?.status === "COMPLETED"
            ? {
                id: `${undoToastTarget.id}:${undoToast!.tap}:${undoToast!.attempt}`,
                message: undoToastMessage(undoToastTarget, state.currentUser.id),
                onUndo: () => void uncompleteAssignment(undoToast!),
                onDismiss: dismissUndoToast,
              }
            : null
        }
        viewModel={viewModel}
      />
      {household && actionTarget && (
        <OccurrenceActionSheet
          assignment={actionTarget}
          householdId={household.id}
          householdTimezone={household.timezone}
          viewerId={state.currentUser.id}
          onClose={() => setActionTargetId(null)}
          onOpenHistory={() => {
            const { choreId, title } = actionTarget
            setActionTargetId(null)
            openChoreHistory({ id: choreId, title }, "my-chores")
          }}
          onOpenSteps={() => {
            const target = actionTarget.id
            setActionTargetId(null)
            choreSteps.openSteps(target, actionSurface)
          }}
          onSubmit={(action) => {
            const target = actionTarget.id
            setActionTargetId(null)
            void performOccurrenceAction(target, action, actionSurface)
          }}
          onRequestSent={(_, message) => {
            setActionTargetId(null)
            setCardFeedback(cardFeedback(actionTarget, message, "success", actionSurface))
            requests.invalidate()
          }}
          onCancelRequest={(requestId) => {
            const target = actionTarget.id
            setActionTargetId(null)
            void cancelRequest(requestId, target, actionSurface)
          }}
          theme={theme}
        />
      )}
      {choreSteps.elements}
    </>
  )
}

/** The Undo toast: the one completion it undoes. */
type UndoToastState = {
  /** The completed assignment, and its household. */
  id: string
  householdId: string
  /** The "I did it" tap it came from: unique, so it names this completion. */
  tap: number
  surface: CardSurface
  /** Failed Undos so far (each gives the toast a fresh six seconds). */
  attempt: number
}
