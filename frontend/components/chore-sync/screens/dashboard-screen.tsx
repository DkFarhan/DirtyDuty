"use client"

import { useCallback, useEffect, useRef, useState } from "react"
import { useRetryOnReturn } from "@/lib/use-retry-on-return"
import { useClearErrorOnReconnect } from "@/lib/household/use-clear-error-on-reconnect"
import { useChoreSync } from "@/lib/chore-sync/store"
import { useProgressMoments } from "@/lib/progress/moments-context"
import { ApiError } from "@/lib/auth/api"
import { choreApi, type AssignmentDTO, type HouseholdDashboard } from "@/lib/household/chores"
import {
  cardFeedback,
  CONFIRMATION_MS,
  flagConfirmation,
  type CardFeedback,
  type CardSurface,
} from "@/lib/household/card-feedback"
import { flagErrorWording, optimisticFlag } from "@/lib/household/household-jobs"
import { useHouseholds } from "@/lib/household/household-context"
import type { Household } from "@/lib/household/api"
import { InviteHousemateDialog } from "../invite-housemate-dialog"
import { notificationApi } from "@/lib/notifications/api"
import {
  householdChoreResource,
  notificationResource,
  useDataSync,
} from "@/lib/data-sync/data-sync-context"
import { openDeadlines } from "@/lib/household/needs-doing"
import { useDeadlineClock } from "@/lib/use-deadline-clock"
import {
  allDashboardAssignments,
  findDashboardAssignment,
  optimisticallyCompleteDashboardAssignment,
  replaceDashboardOccurrence,
  rollbackDashboardAssignmentCompletion,
  updateDashboardAssignment,
} from "@/lib/household/assignment-state"
import {
  optimisticOccurrence,
  runOccurrenceAction,
  type OccurrenceAction,
} from "@/lib/household/occurrence-actions"
import { OccurrenceActionSheet } from "../occurrence-action-sheet"
import { useChoreSteps } from "../use-chore-steps"
import { useChoreRequests } from "../requests/use-chore-requests"
import { takeRequestFocus } from "@/lib/household/requests"
import { getLocalDateKey } from "../week-summary"
import { undoToastMessage } from "@/lib/household/credits"
import { usePushSubscriptionHealth } from "@/lib/notifications/push-health"
import {
  HomeScreenView,
  type HomeNavigationDestination,
  type HomeVisualTheme,
} from "../redesign/home-screen-view"
import {
  createHomeApplicationViewModel,
  thanksDetailFor,
} from "../redesign/home-application-adapter"
import { housemateSheetView } from "../redesign/home-today"
import { HousemateChoreSheet } from "../redesign/housemate-chore-sheet"
import { useProgress } from "@/lib/progress/progress-context"
import { homeBoardRows } from "@/lib/board/board-view"
import { HomeBoardSection } from "../board/home-board-section"
import { useBoard } from "../board/use-board"
import { useStartWithBasics } from "../use-start-with-basics"

export function DashboardScreen({ theme = "dark" }: { theme?: HomeVisualTheme } = {}) {
  const { state, navigate, openNotifications, openBoardPost, openBoardLists, openChoreHistory } =
    useChoreSync()
  const progressMoments = useProgressMoments()
  const {
    state: pushHealth,
    refresh: refreshPushHealth,
    restore: restorePush,
  } = usePushSubscriptionHealth()
  const {
    activeHousehold: household,
    createdHouseholdInvite,
    queueCreatedHouseholdInvite,
  } = useHouseholds()
  const [dashboard, setDashboard] = useState<HouseholdDashboard | null>(null)
  const [dashboardHouseholdId, setDashboardHouseholdId] = useState<string | null>(null)
  const [status, setStatus] = useState<"loading" | "loaded" | "error">("loading")
  const [error, setError] = useState<string | null>(null)
  const [refreshError, setRefreshError] = useState<string | null>(null)
  const [notificationCountError, setNotificationCountError] = useState<string | null>(null)
  const [cardFeedbackState, setCardFeedback] = useState<CardFeedback | null>(null)
  useClearErrorOnReconnect(cardFeedbackState, setCardFeedback)
  const [completingIds, setCompletingIds] = useState<Set<string>>(() => new Set())
  const [flaggingIds, setFlaggingIds] = useState<Set<string>>(() => new Set())
  const [inviteHousehold, setInviteHousehold] = useState<Household | null>(null)
  const [actionTargetId, setActionTargetId] = useState<string | null>(null)
  const [actionSurface, setActionSurface] = useState<CardSurface>("card")
  // Someone else's chore or a household job: the I did it / Remind sheet.
  const [houseTarget, setHouseTarget] = useState<{ id: string; surface: CardSurface } | null>(null)
  // "Marked done · Undo" for six seconds after "I did it", and Undo requests in flight.
  const [undoToast, setUndoToast] = useState<{ id: string; surface: CardSurface } | null>(null)
  const [undoingIds, setUndoingIds] = useState<Set<string>>(() => new Set())
  const { refresh: refreshProgress, status: progressStatus } = useProgress()
  const [unreadCount, setUnreadCount] = useState(0)
  const dashboardRef = useRef<HouseholdDashboard | null>(null)
  const dashboardHouseholdIdRef = useRef<string | null>(null)
  const requestSequence = useRef(0)
  const unreadRequestSequence = useRef(0)
  const loadUnreadCount = useCallback(async () => {
    const requestId = ++unreadRequestSequence.current
    try {
      const result = await notificationApi.unreadCount()
      if (requestId !== unreadRequestSequence.current) return
      setUnreadCount(result.count)
      setNotificationCountError(null)
    } catch (cause) {
      if (requestId !== unreadRequestSequence.current) return
      setNotificationCountError(
        cause instanceof ApiError
          ? cause.message
          : "Unable to refresh notification count. Please try again.",
      )
    }
  }, [])
  const pendingCompletions = useRef(
    new Map<
      string,
      {
        householdId: string
        assignmentId: string
        previous: import("@/lib/household/chores").AssignmentDTO
        incrementedWeekSummary: boolean
        addedToWeek: boolean
        serverConfirmed: boolean
      }
    >(),
  )
  const pendingCompletionIds = useRef(new Set<string>())
  const choreResource = household
    ? householdChoreResource(household.id)
    : "household:none:chores-and-assignments"
  const {
    revision: choresRevision,
    invalidate: invalidateChores,
    claim: claimCompletion,
    release: releaseCompletion,
  } = useDataSync(choreResource)
  const { revision: notificationsRevision } = useDataSync(notificationResource)
  const canInvite = household?.currentUserRole === "OWNER" || household?.currentUserRole === "ADMIN"

  const loadDashboard = useCallback(async () => {
    if (!household) {
      requestSequence.current += 1
      dashboardRef.current = null
      dashboardHouseholdIdRef.current = null
      setDashboard(null)
      setDashboardHouseholdId(null)
      setError("Your household could not be found.")
      setStatus("error")
      return
    }
    const requestId = ++requestSequence.current
    const hasCurrentData =
      dashboardHouseholdIdRef.current === household.id && dashboardRef.current !== null
    if (!hasCurrentData) setStatus("loading")
    try {
      const nextDashboard = await choreApi.dashboard(household.id)
      if (requestId !== requestSequence.current) return
      let reconciledDashboard = nextDashboard
      for (const pending of pendingCompletions.current.values()) {
        if (pending.householdId !== household.id) continue
        // Every list the server can return it in: a When needed job done today is only in
        // jobsDoneToday, so a lost response is still confirmed rather than rolled back.
        const serverAssignment = findDashboardAssignment(reconciledDashboard, pending.assignmentId)
        if (serverAssignment?.status === "COMPLETED") {
          pending.serverConfirmed = true
        } else {
          const optimistic = optimisticallyCompleteDashboardAssignment(
            reconciledDashboard,
            pending.assignmentId,
          )
          if (optimistic) reconciledDashboard = optimistic.dashboard
        }
      }
      dashboardRef.current = reconciledDashboard
      dashboardHouseholdIdRef.current = household.id
      setDashboard(reconciledDashboard)
      setDashboardHouseholdId(household.id)
      setError(null)
      setRefreshError(null)
      setStatus("loaded")
    } catch (cause) {
      if (requestId !== requestSequence.current) return
      const message =
        cause instanceof ApiError
          ? cause.message
          : hasCurrentData
            ? "Unable to refresh your dashboard. Please try again."
            : "Unable to load your dashboard. Please try again."
      if (hasCurrentData) {
        setRefreshError(message)
        return
      }
      setError(message)
      setStatus("error")
    }
  }, [household])

  useEffect(() => {
    void loadDashboard()
    return () => {
      requestSequence.current += 1
    }
  }, [choresRevision, loadDashboard])
  useEffect(() => {
    void loadUnreadCount()
    return () => {
      unreadRequestSequence.current += 1
    }
  }, [loadUnreadCount, notificationsRevision])
  useRetryOnReturn(status === "error" || refreshError !== null, loadDashboard)
  useRetryOnReturn(notificationCountError !== null, loadUnreadCount)

  useEffect(() => {
    if (!createdHouseholdInvite) return
    setInviteHousehold(createdHouseholdInvite)
    queueCreatedHouseholdInvite(null)
  }, [createdHouseholdInvite, queueCreatedHouseholdInvite])

  const completeAssignment = async (
    assignmentId: string,
    surface: CardSurface = "card",
    creditedUserIds?: string[],
  ) => {
    if (!household) return
    const operationKey = `${household.id}:${assignmentId}`
    if (pendingCompletionIds.current.has(operationKey) || !claimCompletion(assignmentId)) return
    const currentDashboard =
      dashboardHouseholdIdRef.current === household.id ? dashboardRef.current : null
    if (!currentDashboard) {
      releaseCompletion(assignmentId)
      return
    }
    const optimistic = optimisticallyCompleteDashboardAssignment(currentDashboard, assignmentId)
    if (!optimistic) {
      releaseCompletion(assignmentId)
      return
    }

    // Progress: "+N" rises from the button at once (nothing happens with Progress off).
    progressMoments.completionStarted(optimistic.previous)
    pendingCompletionIds.current.add(operationKey)
    pendingCompletions.current.set(operationKey, {
      householdId: household.id,
      assignmentId,
      previous: optimistic.previous,
      incrementedWeekSummary: optimistic.incrementedWeekSummary,
      addedToWeek: optimistic.addedToWeek,
      serverConfirmed: false,
    })
    requestSequence.current += 1
    setCompletingIds((current) => new Set(current).add(operationKey))
    dashboardRef.current = optimistic.dashboard
    setDashboard(optimistic.dashboard)
    setCardFeedback(null)
    try {
      const confirmed = await choreApi.complete(household.id, assignmentId, creditedUserIds)
      requestSequence.current += 1
      progressMoments.completionConfirmed(confirmed)
      if (confirmed.actions?.canUndo) setUndoToast({ id: assignmentId, surface })
      if (dashboardHouseholdIdRef.current === household.id && dashboardRef.current) {
        const reconciled = updateDashboardAssignment(dashboardRef.current, confirmed)
        dashboardRef.current = reconciled
        setDashboard(reconciled)
      }
      pendingCompletions.current.delete(operationKey)
      invalidateChores()
    } catch (cause) {
      requestSequence.current += 1
      // Rolled back: a retry may show the "+N" float again.
      progressMoments.completionFailed(optimistic.previous)
      const pending = pendingCompletions.current.get(operationKey)
      if (
        pending &&
        !pending.serverConfirmed &&
        dashboardHouseholdIdRef.current === household.id &&
        dashboardRef.current
      ) {
        const rolledBack = rollbackDashboardAssignmentCompletion(
          dashboardRef.current,
          pending.previous,
          pending.incrementedWeekSummary,
          pending.addedToWeek,
        )
        dashboardRef.current = rolledBack
        setDashboard(rolledBack)
      }
      pendingCompletions.current.delete(operationKey)
      if (dashboardHouseholdIdRef.current === household.id) {
        setCardFeedback(
          cardFeedback(
            optimistic.previous,
            cause instanceof ApiError
              ? cause.message
              : "Unable to complete this chore. Please try again.",
            "error",
            surface,
          ),
        )
      }
      invalidateChores()
    } finally {
      pendingCompletionIds.current.delete(operationKey)
      releaseCompletion(assignmentId)
      setCompletingIds((current) => {
        const next = new Set(current)
        next.delete(operationKey)
        return next
      })
    }
  }

  /**
   * Moves, skips, restores or reassigns one occurrence. The change shows at once and is replaced
   * by the server's answer, or rolled back with an error if the server refuses it.
   */
  const performOccurrenceAction = async (
    assignmentId: string,
    action: OccurrenceAction,
    surface: CardSurface = "card",
  ) => {
    if (!household) return
    const operation = `occurrence:${assignmentId}`
    const previous =
      dashboardHouseholdIdRef.current === household.id
        ? findDashboardAssignment(dashboardRef.current, assignmentId)
        : null
    if (!previous || !claimCompletion(operation)) return
    const apply = (next: HouseholdDashboard) => {
      if (dashboardHouseholdIdRef.current !== household.id) return
      dashboardRef.current = next
      setDashboard(next)
    }
    const todayKey = getLocalDateKey(new Date(), household.timezone)
    const optimistic = optimisticOccurrence(
      previous,
      action,
      household.timezone,
      state.currentUser.id,
    )
    requestSequence.current += 1
    if (dashboardRef.current) {
      apply(
        replaceDashboardOccurrence(
          dashboardRef.current,
          optimistic,
          previous,
          todayKey,
          state.currentUser.id,
        ),
      )
    }
    setCardFeedback(null)
    try {
      const confirmed = await runOccurrenceAction(household.id, assignmentId, action)
      requestSequence.current += 1
      const current = findDashboardAssignment(dashboardRef.current, assignmentId) ?? optimistic
      if (dashboardRef.current) {
        apply(
          replaceDashboardOccurrence(
            dashboardRef.current,
            confirmed,
            current,
            todayKey,
            state.currentUser.id,
          ),
        )
      }
      invalidateChores()
    } catch (cause) {
      requestSequence.current += 1
      const current = findDashboardAssignment(dashboardRef.current, assignmentId)
      if (current && dashboardRef.current) {
        apply(
          replaceDashboardOccurrence(
            dashboardRef.current,
            previous,
            current,
            todayKey,
            state.currentUser.id,
          ),
        )
      }
      if (dashboardHouseholdIdRef.current === household.id) {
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
      invalidateChores()
    } finally {
      releaseCompletion(operation)
    }
  }

  /**
   * Undo "I did it": the server puts the chore back as it was (its points, quests, medals and the
   * turn too), then Home reloads, since an "After it's done" or "When needed" chore's next copy goes.
   */
  const uncompleteAssignment = async (assignmentId: string, surface: CardSurface = "card") => {
    if (!household) return
    const operation = `undo:${assignmentId}`
    const previous =
      dashboardHouseholdIdRef.current === household.id
        ? findDashboardAssignment(dashboardRef.current, assignmentId)
        : null
    if (!previous || !claimCompletion(operation)) return
    setUndoToast(null)
    setCardFeedback(null)
    setUndoingIds((current) => new Set(current).add(assignmentId))
    try {
      const restored = await choreApi.uncomplete(household.id, assignmentId)
      requestSequence.current += 1
      if (dashboardHouseholdIdRef.current === household.id && dashboardRef.current) {
        dashboardRef.current = updateDashboardAssignment(dashboardRef.current, restored)
        setDashboard(dashboardRef.current)
      }
      refreshProgress()
      invalidateChores()
      void loadDashboard()
    } catch (cause) {
      if (dashboardHouseholdIdRef.current === household.id) {
        setCardFeedback(
          cardFeedback(
            previous,
            cause instanceof ApiError ? cause.message : "Unable to undo this. Please try again.",
            "error",
            surface,
          ),
        )
      }
      invalidateChores()
    } finally {
      releaseCompletion(operation)
      setUndoingIds((current) => {
        const next = new Set(current)
        next.delete(assignmentId)
        return next
      })
    }
  }

  /** "Needs doing": shows the flag at once, then the server's answer, or rolls back with its message. */
  const flagAssignment = async (assignmentId: string) => {
    if (!household) return
    const operation = `flag:${assignmentId}`
    const previous =
      dashboardHouseholdIdRef.current === household.id
        ? findDashboardAssignment(dashboardRef.current, assignmentId)
        : null
    if (!previous || !claimCompletion(operation)) return
    const apply = (next: AssignmentDTO) => {
      if (dashboardHouseholdIdRef.current !== household.id || !dashboardRef.current) return
      dashboardRef.current = updateDashboardAssignment(dashboardRef.current, next)
      setDashboard(dashboardRef.current)
    }
    requestSequence.current += 1
    apply(
      optimisticFlag(previous, {
        userId: state.currentUser.id,
        displayName: state.currentUser.name,
      }),
    )
    setFlaggingIds((current) => new Set(current).add(assignmentId))
    setCardFeedback(null)
    try {
      const confirmed = await choreApi.flag(household.id, assignmentId)
      requestSequence.current += 1
      apply(confirmed)
      setCardFeedback(
        cardFeedback(
          confirmed,
          flagConfirmation(confirmed, state.currentUser.id),
          "success",
          "job",
        ),
      )
      invalidateChores()
    } catch (cause) {
      requestSequence.current += 1
      apply(previous)
      if (dashboardHouseholdIdRef.current === household.id) {
        setCardFeedback(
          cardFeedback(
            previous,
            cause instanceof ApiError
              ? flagErrorWording(cause.message)
              : "Unable to flag this job. Please try again.",
            "error",
            "job",
          ),
        )
      }
      invalidateChores()
    } finally {
      releaseCompletion(operation)
      setFlaggingIds((current) => {
        const next = new Set(current)
        next.delete(assignmentId)
        return next
      })
    }
  }

  // Confirmations clear themselves; errors stay until the next action.
  useEffect(() => {
    if (cardFeedbackState?.tone !== "success") return
    const timer = window.setTimeout(() => setCardFeedback(null), CONFIRMATION_MS)
    return () => window.clearTimeout(timer)
  }, [cardFeedbackState])

  // Hand-off and swap requests (E11): the card at the top, and Cancel request on my own cards.
  const requests = useChoreRequests(household?.id ?? null, household?.timezone ?? "UTC")
  const [focusRequestId] = useState(() => takeRequestFocus())
  const requestCount = requests.items.length
  useEffect(() => {
    if (!focusRequestId || requestCount === 0) return
    const target =
      document.querySelector<HTMLElement>(`[data-request-id="${focusRequestId}"]`) ??
      document.getElementById("requests-for-you")
    target?.scrollIntoView({ block: "center" })
  }, [focusRequestId, requestCount])
  const cancelRequest = async (requestId: string, choreId: string, surface: CardSurface) => {
    const assignment = findDashboardAssignment(dashboardRef.current, choreId)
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

  // Checklists (E12): the tick sheet, and "Mark done anyway?" before completing with steps left.
  const choreSteps = useChoreSteps({
    householdId: household?.id ?? null,
    householdTimezone: household?.timezone ?? "UTC",
    viewer: { userId: state.currentUser.id, displayName: state.currentUser.name },
    theme: theme === "dark" ? "dark" : "light",
    find: (id) =>
      household && dashboardHouseholdIdRef.current === household.id
        ? findDashboardAssignment(dashboardRef.current, id)
        : null,
    apply: (next) => {
      if (!household || dashboardHouseholdIdRef.current !== household.id || !dashboardRef.current) {
        return
      }
      requestSequence.current += 1
      dashboardRef.current = updateDashboardAssignment(dashboardRef.current, next)
      setDashboard(dashboardRef.current)
    },
    complete: (id, surface, creditedUserIds) =>
      void completeAssignment(id, surface, creditedUserIds),
    isCompleting: (id) => (household ? completingIds.has(`${household.id}:${id}`) : false),
  })

  const setInviteOpen = useCallback((open: boolean) => {
    if (!open) setInviteHousehold(null)
  }, [])
  const visibleStatus =
    household && dashboardHouseholdId !== household.id && status !== "error" ? "loading" : status
  const currentDashboard = household && dashboardHouseholdId === household.id ? dashboard : null
  const basics = useStartWithBasics("dashboard")
  // A chore turns Overdue the moment its deadline passes, and a new day begins at midnight, while Home stays open.
  useDeadlineClock(
    openDeadlines(allDashboardAssignments(currentDashboard)),
    household?.timezone ?? "UTC",
  )
  const boardLoad = useBoard(household?.id ?? null)
  const { board } = boardLoad
  const viewModel = createHomeApplicationViewModel({
    dashboard: currentDashboard,
    householdId: household?.id ?? null,
    householdName: household?.name ?? "Your household",
    householdTimezone: household?.timezone ?? "UTC",
    currentUserId: state.currentUser.id,
    displayName: state.currentUser.name,
    notificationCount: unreadCount,
    status: visibleStatus,
    errorMessage: error,
    refreshError,
    actionError: null,
    cardFeedback: cardFeedbackState,
    notificationCountError: notificationCountError && "Your notification count couldn’t be loaded.",
    boardError: boardLoad.unanswered ? "The Board couldn’t be loaded." : null,
    completingIds,
    flaggingIds,
    pushHealth,
    basics: { canManage: basics.canManage, adding: basics.adding, error: basics.error },
    requests: requests.items,
    requestBusyId: requests.busyId,
    requestError:
      requests.feedback?.tone === "error"
        ? { requestId: requests.feedback.requestId, message: requests.feedback.message }
        : null,
    undoingIds,
  })
  const houseAssignment = houseTarget
    ? findDashboardAssignment(currentDashboard, houseTarget.id)
    : null
  const houseFeedback =
    houseTarget && cardFeedbackState?.assignmentId === houseTarget.id ? cardFeedbackState : null
  const houseView =
    household && houseTarget && houseAssignment
      ? housemateSheetView(
          houseAssignment,
          state.currentUser.id,
          household.timezone,
          Date.now(),
          (assignment) => thanksDetailFor(assignment, household.timezone),
        )
      : null
  // The sheet's "Reminder sent" is worked out from the time of the render: re-render when the
  // 2-hour window ends, so it turns into "Remind again" while the sheet stays open.
  const [, setReminderTick] = useState(0)
  const remindAgainAt =
    houseView?.reminder?.state === "reminder-sent" ? houseView.reminder.remindAgainAt : null
  useEffect(() => {
    if (remindAgainAt === null) return
    const timer = window.setTimeout(
      () => setReminderTick((tick) => tick + 1),
      Math.max(0, remindAgainAt - Date.now()),
    )
    return () => window.clearTimeout(timer)
  }, [remindAgainAt])
  const dismissUndoToast = useCallback(() => setUndoToast(null), [])
  const undoTarget = undoToast ? findDashboardAssignment(currentDashboard, undoToast.id) : null
  const onNavigate = (destination: HomeNavigationDestination) =>
    navigate(destination === "home" ? "dashboard" : destination)
  const onPushAction = () => {
    if (pushHealth.reason === "check-failed") {
      void refreshPushHealth(true)
    } else if (pushHealth.reason === "permission-denied") {
      openNotifications("dashboard")
    } else {
      void restorePush()
    }
  }
  /** "Try again" loads everything that failed, and only that. */
  const loadWhatFailed = () => {
    if (status === "error" || refreshError) void loadDashboard()
    if (notificationCountError) void loadUnreadCount()
    if (boardLoad.unanswered) boardLoad.retry()
    if (pushHealth.reason === "check-failed") void refreshPushHealth(true)
    if (requests.failed) void requests.reload()
    if (progressStatus === "error") refreshProgress()
  }
  return (
    <>
      <HomeScreenView
        activeDestination="home"
        boardSection={
          board && (
            <HomeBoardSection
              onOpenBoard={() => navigate("board")}
              onOpenPost={(postId) => openBoardPost(postId, "dashboard")}
              onOpenShopping={(listId) => openBoardLists(listId)}
              rows={homeBoardRows(board.posts, household?.timezone ?? "UTC")}
              shopping={board.shopping}
              theme={theme === "dark" ? "dark" : "light"}
              unseenCount={board.unseenCount}
            />
          )
        }
        onCompleteChore={(id, surface) => choreSteps.requestComplete(id, surface)}
        onOpenSteps={(id, surface) => choreSteps.openSteps(id, surface)}
        onCancelRequest={(requestId, choreId) => void cancelRequest(requestId, choreId, "card")}
        onAcceptRequest={requests.accept}
        onDeclineRequest={requests.decline}
        onUndoChore={(id, surface) => void uncompleteAssignment(id, surface)}
        onOpenHouseChore={(id, surface) => {
          setCardFeedback(null)
          setHouseTarget({ id, surface })
        }}
        undoToast={
          undoToast && undoTarget?.status === "COMPLETED"
            ? {
                id: undoToast.id,
                message: undoToastMessage(undoTarget, state.currentUser.id),
                onUndo: () => void uncompleteAssignment(undoToast.id, undoToast.surface),
                onDismiss: dismissUndoToast,
              }
            : null
        }
        onOpenChoreActions={(id, surface = "card") => {
          setActionSurface(surface)
          setActionTargetId(id)
        }}
        onNavigate={onNavigate}
        onOpenNotifications={() => openNotifications("dashboard")}
        onPushAction={onPushAction}
        onRetry={loadWhatFailed}
        onRetryBoard={boardLoad.retry}
        onRetryNotificationCount={() => void loadUnreadCount()}
        onAddChore={basics.makeOwn}
        theme={theme}
        viewModel={viewModel}
      />
      {household && actionTargetId && findDashboardAssignment(currentDashboard, actionTargetId) && (
        <OccurrenceActionSheet
          assignment={findDashboardAssignment(currentDashboard, actionTargetId)!}
          householdId={household.id}
          householdTimezone={household.timezone}
          viewerId={state.currentUser.id}
          onClose={() => setActionTargetId(null)}
          onOpenHistory={() => {
            const { choreId, title } = findDashboardAssignment(currentDashboard, actionTargetId)!
            setActionTargetId(null)
            openChoreHistory({ id: choreId, title }, "dashboard")
          }}
          onOpenSteps={() => {
            const target = actionTargetId
            setActionTargetId(null)
            choreSteps.openSteps(target, actionSurface)
          }}
          onSubmit={(action) => {
            const target = actionTargetId
            setActionTargetId(null)
            void performOccurrenceAction(target, action, actionSurface)
          }}
          onRequestSent={(_, message) => {
            const assignment = findDashboardAssignment(currentDashboard, actionTargetId)
            setActionTargetId(null)
            if (assignment) {
              setCardFeedback(cardFeedback(assignment, message, "success", actionSurface))
            }
            requests.invalidate()
          }}
          onCancelRequest={(requestId) => {
            const target = actionTargetId
            setActionTargetId(null)
            void cancelRequest(requestId, target, actionSurface)
          }}
          theme={theme}
        />
      )}
      {household && houseTarget && houseAssignment && houseView && (
        <HousemateChoreSheet
          completing={completingIds.has(`${household.id}:${houseTarget.id}`)}
          error={houseFeedback?.tone === "error" ? houseFeedback.message : null}
          onClose={() => setHouseTarget(null)}
          onComplete={() => {
            const target = houseTarget
            setHouseTarget(null)
            choreSteps.requestComplete(target.id, target.surface)
          }}
          onOpenHistory={() => {
            const { choreId, title } = houseAssignment
            setHouseTarget(null)
            openChoreHistory({ id: choreId, title }, "dashboard")
          }}
          onOpenSteps={() => {
            const target = houseTarget
            setHouseTarget(null)
            choreSteps.openSteps(target.id, target.surface)
          }}
          onRemind={() => void flagAssignment(houseTarget.id)}
          reminding={flaggingIds.has(houseTarget.id)}
          theme={theme}
          view={houseView}
        />
      )}
      {choreSteps.elements}
      {household && canInvite && (
        <InviteHousemateDialog
          household={inviteHousehold ?? household}
          onOpenChange={setInviteOpen}
          open={inviteHousehold !== null}
          theme={theme}
        />
      )}
    </>
  )
}
