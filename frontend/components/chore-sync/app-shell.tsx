"use client"

import { useEffect, useRef } from "react"
import { ThemeProvider, useTheme } from "@/components/theme/theme-provider"
import type { Screen } from "@/lib/chore-sync/types"
import { AUTH_OFFLINE_ERROR, AuthProvider, useAuth } from "@/lib/auth/auth-context"
import { getAuthRedirect } from "@/lib/auth/routing"
import { addressFor, syncTitle } from "@/lib/app-address"
import { afterSheetHistory } from "@/lib/sheet-history"
import { ChoreSyncProvider, useChoreSync } from "@/lib/chore-sync/store"
import { HouseholdProvider, useHouseholds } from "@/lib/household/household-context"
import {
  DataSyncProvider,
  notificationResource,
  useDataSync,
} from "@/lib/data-sync/data-sync-context"
import { notificationApi } from "@/lib/notifications/api"
import { getHouseholdRedirect, mayOpen } from "@/lib/household/routing"
import { WelcomeToast } from "./welcome-toast"
import { JoinLinkProvider, useJoinLink } from "@/lib/household/join-link-context"
import { DashboardScreen } from "./screens/dashboard-screen"
import {
  ActivityScreen,
  AdminScreen,
  AppearanceScreen,
  AwayModeScreen,
  BoardPastScreen,
  BoardPostFormScreen,
  BoardPostScreen,
  BoardScreen,
  CalendarScreen,
  ChoreFormScreen,
  ChoreHistoryScreen,
  CreateHouseholdScreen,
  DisplayNamePersonalizationScreen,
  EditProfileScreen,
  EmailVerificationScreen,
  ForgotPasswordScreen,
  HallOfFameScreen,
  HelpSupportScreen,
  HouseholdScreen,
  HouseholdSettingsScreen,
  InsightsScreen,
  JoinHouseholdScreen,
  JoinLinkScreen,
  LegalAcceptanceScreen,
  LoginScreen,
  MyChoresScreen,
  NotificationPreferencesScreen,
  NotificationsScreen,
  PrivacySecurityScreen,
  ProfileScreen,
  ProgressScreen,
  RegisterScreen,
  ResetPasswordScreen,
  TrophyCaseScreen,
  WelcomeScreen,
} from "./screen-files"
import type { LazyScreen } from "./lazy-screen"
import { ScreenSlot } from "./screen-slot"
import { AppLaunchGate } from "./launch-experience"
import { AppShellError, AppShellLoading } from "./app-shell-status"
import styles from "./app-shell.module.css"
import profileStyles from "./screens/profile-screen-view.module.css"
import { PushSubscriptionHealthProvider } from "@/lib/notifications/push-health"
import { BoardUnseenProvider } from "./board/board-unseen-provider"
import { ProgressMomentsProvider } from "@/lib/progress/moments-context"
import { rememberTappedAlert, takeTappedAlert } from "@/lib/notifications/tapped-alert"
import { ProgressProvider } from "@/lib/progress/progress-context"
import { ProgressStoriesProvider } from "@/lib/progress/stories-context"
import { ThanksProvider } from "@/lib/progress/thanks-context"
import { ProgressMomentLayer } from "@/components/progress/moments/moment-layer"
import { ProgressStoryLayer } from "@/components/progress/stories/story-layer"
import { KeepPlace } from "@/components/site-footer/keep-place"

const screenTargets = new Map<string, Screen>([
  ["dashboard", "dashboard"],
  ["my-chores", "my-chores"],
  ["board", "board"],
  ["household", "household"],
  ["progress", "progress"],
  ["notifications", "notifications"],
  ["profile", "profile"],
  ["appearance", "appearance"],
  ["household-settings", "household-settings"],
  ["admin", "admin"],
  ["privacy-security", "privacy-security"],
  ["legal-acceptance", "legal-acceptance"],
  ["away-mode", "away-mode"],
  ["help-support", "help-support"],
])

/** Screens a start can open on besides Home (an address, a reload, a tapped alert). */
const startScreens: Partial<Record<Screen, LazyScreen<never>>> = {
  login: LoginScreen,
  register: RegisterScreen,
  "forgot-password": ForgotPasswordScreen,
  "reset-password": ResetPasswordScreen,
  "join-link": JoinLinkScreen,
  "my-chores": MyChoresScreen,
  board: BoardScreen,
  household: HouseholdScreen,
  progress: ProgressScreen,
  notifications: NotificationsScreen,
}

/** The file this start will need, fetched beside the sign-in check instead of after it. */
function startScreen(screen: Screen) {
  const asked = new URLSearchParams(window.location.search).get("screen")
  const target = (asked && screenTargets.get(asked)) || screen
  // "/" starts on sign-in too, on the way Home.
  if (target === "login" && window.location.pathname !== "/login") return undefined
  return startScreens[target]
}

/** The screen to show now. Which one is decided at once; {@link ScreenSlot} waits for its file. */
function useCurrentScreen(): React.ReactElement {
  const {
    screen,
    adminTab,
    redirect,
    openBoardPost,
    openBoardLists,
    setCurrentUser,
    pendingAccountDeletionUserId,
    clearAccountDeletion,
  } = useChoreSync()
  const { user, isAuthenticated, isLoading, authError, refreshUser, features } = useAuth()
  const { resolvedTheme } = useTheme()
  const skipNextRouteGuard = useRef(false)
  const {
    households,
    activeHousehold,
    status: householdStatus,
    error: householdError,
    refresh: refreshHouseholds,
  } = useHouseholds()
  const allowed = mayOpen(screen, activeHousehold?.currentUserRole)
  const verificationEnabled = features.emailVerification !== false
  const emailVerified = !verificationEnabled || user?.emailVerified === true
  const { pending: pendingLink } = useJoinLink()
  const { invalidate: refreshNotificationCounts } = useDataSync(notificationResource)

  useEffect(() => {
    // If this fails, the screen's own turn tries again and says so.
    if (isLoading)
      startScreen(screen)
        ?.load()
        .catch(() => undefined)
  }, [isLoading, screen])

  // Before the query navigation below: the store tags every history entry with the signed-in
  // user, and an entry written before it knows them could not be restored by Back (effects run
  // in declaration order).
  useEffect(() => {
    if (user) {
      const returned = setCurrentUser({
        id: user.userId,
        name: user.displayName,
        avatar: user.displayName.slice(0, 1).toUpperCase(),
        isAdmin: false,
      })
      // The guard below still sees the screen before it; it checks this one next time.
      if (returned) skipNextRouteGuard.current = true
    }
  }, [setCurrentUser, user])

  // Who is here isn't known yet: offline at the start, for one. Where they were going must wait, or
  // it would be lost to sign-in and end on Home.
  const undecided = authError !== null && !isAuthenticated

  useEffect(() => {
    if (isLoading || undecided) return

    const target = new URLSearchParams(window.location.search).get("screen")
    const screenTarget = target ? screenTargets.get(target) : undefined
    if (screenTarget) {
      const params = new URLSearchParams(window.location.search)
      // A board notification opens its post (/?screen=board&postId=…) or list (&listId=…).
      const postId = screenTarget === "board" ? params.get("postId") : null
      const listId = screenTarget === "board" ? params.get("listId") : null
      skipNextRouteGuard.current = (postId ? "board-post" : screenTarget) !== screen
      // Opened by the app, not the person: replaces this entry, so Back doesn't reopen it.
      if (postId) openBoardPost(postId, "board", "replace")
      else if (listId) openBoardLists(listId, "replace")
      else redirect(screenTarget)
      params.delete("screen")
      params.delete("returnTo")
      params.delete("postId")
      params.delete("listId")
      const notificationId = params.get("notificationId")
      if (notificationId) rememberTappedAlert(notificationId)
      params.delete("notificationId")
      const query = params.toString()
      window.history.replaceState(
        window.history.state,
        "",
        query ? `${window.location.pathname}?${query}` : window.location.pathname,
      )
    }
  }, [isLoading, openBoardLists, openBoardPost, redirect, screen, undecided])

  // From a tapped phone alert: that notification is read, and only that one, after signing in if
  // needed. If this fails it stays new until Notifications is opened.
  useEffect(() => {
    if (isLoading || !isAuthenticated) return
    // Taken whoever signed in: another account can't read it, and it isn't kept for later.
    const notificationId = takeTappedAlert()
    if (!notificationId) return
    void notificationApi
      .markRead(notificationId)
      .then(refreshNotificationCounts)
      .catch(() => undefined)
  }, [isAuthenticated, isLoading, refreshNotificationCounts])

  useEffect(() => {
    if (
      !isLoading &&
      pendingAccountDeletionUserId !== null &&
      (!isAuthenticated || pendingAccountDeletionUserId !== user?.userId)
    ) {
      clearAccountDeletion()
    }
  }, [clearAccountDeletion, isAuthenticated, isLoading, pendingAccountDeletionUserId, user?.userId])

  useEffect(() => {
    if (undecided) return
    if (skipNextRouteGuard.current) {
      skipNextRouteGuard.current = false
      return
    }

    const authRedirect = getAuthRedirect(
      screen,
      isAuthenticated,
      isLoading,
      emailVerified,
      user?.displayNamePersonalizationPending,
    )
    const target =
      authRedirect ??
      (isAuthenticated && emailVerified
        ? (getHouseholdRedirect(screen, true, householdStatus, households.length) ??
          (allowed ? null : "dashboard"))
        : null)
    // The app moved, not the person: replace the entry so Back doesn't return to a screen that
    // would only redirect again.
    if (target) redirect(target)
  }, [
    allowed,
    householdStatus,
    households.length,
    isAuthenticated,
    isLoading,
    redirect,
    screen,
    emailVerified,
    undecided,
    user?.displayNamePersonalizationPending,
  ])

  // Sign-in that opened at "/" (a phone alert, the return from Google) moves to its own address, so
  // a refresh stays on it. Runs after the sign-in screen's own effects: it reads the query first.
  const signingIn = !isLoading && !isAuthenticated && !authError && screen === "login"
  useEffect(() => {
    if (!signingIn) return
    let left = false
    afterSheetHistory(() => {
      // It may have waited, and the entry is another screen's by now.
      const address = left ? undefined : addressFor("login")
      if (!address) return
      window.history.replaceState(window.history.state, "", address)
      syncTitle()
    })
    return () => {
      left = true
    }
  }, [signingIn])

  // Someone who signed up or signed in to join a household link joins as soon as they're through
  // sign-in, email verification, the legal step and choosing a display name.
  const readyForPendingJoin =
    isAuthenticated &&
    emailVerified &&
    !user?.legalAcceptanceRequired &&
    !user?.displayNamePersonalizationPending &&
    householdStatus !== "loading" &&
    householdStatus !== "error"
  useEffect(() => {
    if (pendingLink?.autoJoin && readyForPendingJoin && screen !== "join-link") {
      redirect("join-link")
    }
  }, [pendingLink?.autoJoin, readyForPendingJoin, redirect, screen])

  useEffect(() => {
    if (isAuthenticated && screen === "legal-acceptance" && !user?.legalAcceptanceRequired) {
      // Reading a policy on the way loses where they were going; an invite link is still kept.
      redirect(pendingLink ? "join-link" : "welcome")
    }
  }, [isAuthenticated, pendingLink, redirect, screen, user?.legalAcceptanceRequired])

  if (isLoading) return <AppShellLoading />

  if (isAuthenticated && user?.legalAcceptanceRequired) {
    if (!emailVerified) return <EmailVerificationScreen />
    return <LegalAcceptanceScreen theme={resolvedTheme} />
  }

  if (isAuthenticated && user && !emailVerified) return <EmailVerificationScreen />

  if (authError) {
    return (
      <AppShellError
        message={authError}
        onRetry={() => void refreshUser().catch(() => undefined)}
        {...(authError === AUTH_OFFLINE_ERROR
          ? { title: "Can’t reach DirtyDuty", retryLabel: "Try again" }
          : { title: "Something went wrong" })}
      />
    )
  }

  if (isAuthenticated && householdStatus === "loading") return <AppShellLoading />

  if (isAuthenticated && householdStatus === "error") {
    return (
      <AppShellError
        title="Something went wrong"
        message={householdError ?? "Unable to load your households. Please try again."}
        onRetry={() => void refreshHouseholds().catch(() => undefined)}
      />
    )
  }

  if (
    isAuthenticated &&
    user?.displayNamePersonalizationPending &&
    emailVerified &&
    !user.legalAcceptanceRequired &&
    screen !== "privacy-security" &&
    screen !== "forgot-password" &&
    screen !== "reset-password"
  ) {
    return <DisplayNamePersonalizationScreen key={user.userId} />
  }

  if (screen === "display-name-personalization" && !user?.displayNamePersonalizationPending) {
    return <WelcomeScreen />
  }

  // On its way Home (above).
  if (!allowed) return <AppShellLoading />

  switch (screen) {
    case "login":
      return <LoginScreen />
    case "register":
      return <RegisterScreen />
    case "verify-email":
      return isAuthenticated && !emailVerified ? <EmailVerificationScreen /> : <WelcomeScreen />
    case "forgot-password":
      return <ForgotPasswordScreen initialEmail={user?.email ?? ""} />
    case "reset-password":
      return <ResetPasswordScreen />
    case "welcome":
      return <WelcomeScreen />
    case "display-name-personalization":
      return <DisplayNamePersonalizationScreen key={user?.userId} />
    case "create-household":
      return <CreateHouseholdScreen />
    case "join-household":
      return <JoinHouseholdScreen />
    case "join-link":
      return <JoinLinkScreen />
    case "dashboard":
      return <DashboardScreen theme={resolvedTheme} />
    case "my-chores":
      return <MyChoresScreen theme={resolvedTheme} />
    case "calendar":
      return <CalendarScreen theme={resolvedTheme} />
    case "board":
      return <BoardScreen theme={resolvedTheme} />
    case "board-post":
      return <BoardPostScreen theme={resolvedTheme} />
    case "board-post-form":
      return <BoardPostFormScreen theme={resolvedTheme} />
    case "board-past":
      return <BoardPastScreen theme={resolvedTheme} />
    case "household":
      return <HouseholdScreen theme={resolvedTheme} />
    case "progress":
      return <ProgressScreen theme={resolvedTheme} />
    case "trophy-case":
      return <TrophyCaseScreen theme={resolvedTheme} />
    case "hall-of-fame":
      return <HallOfFameScreen theme={resolvedTheme} />
    case "admin":
      return <AdminScreen initialTab={adminTab} theme={resolvedTheme} />
    case "create-chore":
      return <ChoreFormScreen theme={resolvedTheme} />
    case "edit-chore":
      return <ChoreFormScreen theme={resolvedTheme} />
    case "profile":
      return <ProfileScreen theme={resolvedTheme} />
    case "appearance":
      return <AppearanceScreen theme={resolvedTheme} />
    case "insights":
      return <InsightsScreen theme={resolvedTheme} />
    case "household-settings":
      return <HouseholdSettingsScreen theme={resolvedTheme} />
    case "notifications":
      return <NotificationsScreen theme={resolvedTheme} />
    case "notification-preferences":
      return <NotificationPreferencesScreen theme={resolvedTheme} />
    case "edit-profile":
      return <EditProfileScreen theme={resolvedTheme} />
    case "privacy-security":
      return <PrivacySecurityScreen theme={resolvedTheme} />
    case "help-support":
      return <HelpSupportScreen theme={resolvedTheme} />
    case "away-mode":
      return <AwayModeScreen theme={resolvedTheme} />
    case "activity":
      return <ActivityScreen theme={resolvedTheme} />
    case "chore-history":
      return <ChoreHistoryScreen theme={resolvedTheme} />
    case "legal-acceptance":
      return <LegalAcceptanceScreen theme={resolvedTheme} />
    default:
      return <LoginScreen />
  }
}

function ScreenRouter() {
  return <ScreenSlot>{useCurrentScreen()}</ScreenSlot>
}

function useHouseholdRefreshNoticeVisible() {
  const { error, status } = useHouseholds()
  return Boolean(error) && status !== "loading" && status !== "error"
}

export function HouseholdRefreshNotice() {
  const { error, refresh } = useHouseholds()
  const { resolvedTheme } = useTheme()
  if (!useHouseholdRefreshNoticeVisible()) return null

  return (
    <div
      className={`flex items-center gap-3 px-4 py-2 pt-[calc(0.5rem+env(safe-area-inset-top))] text-xs ${profileStyles.uiTheme} ${resolvedTheme === "light" ? profileStyles.uiLight : ""} ${styles.refreshNotice}`}
      role="alert"
    >
      <p className="flex-1">{error}</p>
      <button
        className="shrink-0 font-bold underline underline-offset-2"
        onClick={() => void refresh().catch(() => undefined)}
        type="button"
      >
        Retry
      </button>
    </div>
  )
}

/**
 * The refresh banner already clears the status bar, so the screen below it must not add the top
 * inset again. Always rendered (display: contents) so toggling the banner never remounts the screen.
 */
export function ScreenTopInset({ children }: { children: React.ReactNode }) {
  const noticeVisible = useHouseholdRefreshNoticeVisible()
  return (
    <div
      data-testid="screen-top-inset"
      style={
        {
          display: "contents",
          ...(noticeVisible ? { "--app-safe-top": "0px" } : {}),
        } as React.CSSProperties
      }
    >
      {children}
    </div>
  )
}

/** Thanks (Progress phase 7): the sticker sheet follows the app's theme. */
function ThemedThanksProvider({ children }: { children: React.ReactNode }) {
  const { resolvedTheme } = useTheme()
  return <ThanksProvider theme={resolvedTheme}>{children}</ThanksProvider>
}

export function AppShell({
  initialScreen = "login",
  joinToken,
}: {
  initialScreen?: Screen
  /** From /join/<token>: the household link to preview and join. */
  joinToken?: string
}) {
  return (
    <ThemeProvider>
      <AuthProvider>
        <DataSyncProvider>
          <HouseholdProvider>
            <JoinLinkProvider initialToken={joinToken}>
              <ChoreSyncProvider initialScreen={initialScreen}>
                <ProgressProvider>
                  <ProgressStoriesProvider>
                    <ProgressMomentsProvider>
                      <ThemedThanksProvider>
                        <PushSubscriptionHealthProvider>
                          <BoardUnseenProvider>
                            {/* Each screen paints its own background. The wrapper uses the theme-color
                      canvas so any edge it shows (landscape notch insets, overscroll) matches the
                      screens, and its side padding keeps landscape content clear of the notch now
                      that the viewport covers the whole display. */}
                            <div className="min-h-screen flex items-start justify-center bg-[#edf8f4] dark:bg-[#061923]">
                              {/* data-app-root: made inert behind an open Progress moment. */}
                              <div
                                className="w-full min-h-screen relative overflow-hidden max-w-none shadow-none pl-[env(safe-area-inset-left)] pr-[env(safe-area-inset-right)]"
                                data-app-root=""
                              >
                                <AppLaunchGate>
                                  <HouseholdRefreshNotice />
                                  <ScreenTopInset>
                                    <ScreenRouter />
                                  </ScreenTopInset>
                                  <WelcomeToast />
                                </AppLaunchGate>
                              </div>
                              <ProgressMomentLayer />
                              <ProgressStoryLayer />
                              <KeepPlace />
                            </div>
                          </BoardUnseenProvider>
                        </PushSubscriptionHealthProvider>
                      </ThemedThanksProvider>
                    </ProgressMomentsProvider>
                  </ProgressStoriesProvider>
                </ProgressProvider>
              </ChoreSyncProvider>
            </JoinLinkProvider>
          </HouseholdProvider>
        </DataSyncProvider>
      </AuthProvider>
    </ThemeProvider>
  )
}
