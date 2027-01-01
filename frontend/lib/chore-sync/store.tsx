"use client"

import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
} from "react"
import { addressFor, syncTitle } from "@/lib/app-address"
import {
  afterSheetHistory,
  entryOwner,
  handleSheetPop,
  initSheetHistory,
  retireScreenEntry,
  sheetHistorySettled,
  withoutSheetMarker,
  writeScreenEntry,
  type ScreenWrite,
} from "@/lib/sheet-history"
import type { ActivityVisit } from "@/lib/activity/visit"
import type { AppState, Chore, Member, Screen } from "./types"
import { initialState } from "./mock-data"
import { createVisitViews, type VisitViews } from "./visit-views"
import { keepForReload, keepVisit, takeReloadVisit, type ReloadVisit } from "./reload-visit"
import { screenChanges } from "./start-at-top"

const validReturnScreens = new Set<Screen>([
  "dashboard",
  "my-chores",
  "calendar",
  "board",
  "household",
  "progress",
  "admin",
  "profile",
  "household-settings",
])

/** The bottom-nav destinations; Profile's Back (behind the avatar ring) returns to the last one. */
export type MainTab = "dashboard" | "my-chores" | "board" | "household" | "progress"
const mainTabs = new Set<Screen>(["dashboard", "my-chores", "board", "household", "progress"])

/**
 * Screens a reload keeps, rather than starting again from the route's own screen: the signed-out
 * ones, and signed-in screens that show no particular record (F40). The app shell's guards still
 * move on from one that isn't allowed once sign-in and households have loaded.
 */
const restorableScreens = new Set<Screen>([
  "login",
  "register",
  "forgot-password",
  "dashboard",
  "my-chores",
  "calendar",
  "board",
  "board-past",
  "household",
  "progress",
  "trophy-case",
  "hall-of-fame",
  "admin",
  "profile",
  "household-settings",
  "notifications",
  "notification-preferences",
  "edit-profile",
  "appearance",
  "privacy-security",
  "help-support",
  "insights",
  "activity",
])

/** The screen a reload starts on (see {@link restorableScreens} and refusedRestoreFallback). */
function reloadScreen(restored: Screen | null, initialScreen: Screen): Screen {
  if (!restored || restored === initialScreen) return initialScreen
  if (restorableScreens.has(restored)) return restored
  // A screen bound to a record (a chore, a post, a draft) reopens on its parent: the record's
  // view isn't trusted before the signed-in user is known, and a draft isn't kept.
  return refusedRestoreFallback[restored] ?? initialScreen
}

type HistoryMode = "push" | "replace" | "none"

/**
 * Screens bound to a record in their {@link View} (a chore, a post, a draft, a member's away mode),
 * and the screen to show instead when Back reaches one whose record was saved for another user.
 * Shown without its record, such a screen would edit or act on the wrong thing (an "edit" form
 * that creates, a new post in place of an edit), so it is never shown that way.
 */
const refusedRestoreFallback: Partial<Record<Screen, Screen>> = {
  "edit-chore": "admin",
  "create-chore": "admin",
  "board-post": "board",
  "board-post-form": "board",
  "away-mode": "profile",
  "chore-history": "dashboard",
}

function historyScreen(state: unknown): Screen | null {
  const value = (state as { ddScreen?: unknown } | null)?.ddScreen
  return typeof value === "string" ? (value as Screen) : null
}

function historyView(state: unknown): View | null {
  const value = (state as { ddView?: unknown } | null)?.ddView
  return value && typeof value === "object" ? (value as View) : null
}

/**
 * The screen a visit was opened from, whose entry is right below it: where Back goes. {@link from}
 * is the one below that (no further). Kept on the entry, so Back and Forward know it too.
 */
type CameFrom = { screen: Screen; owner: string; view: View; from?: CameFrom }

function historyFrom(state: unknown): CameFrom | null {
  const value = (state as { ddFrom?: unknown } | null)?.ddFrom
  return value && typeof value === "object" ? (value as CameFrom) : null
}

/** The signed-in user an entry's {@link View} was saved for (null: nobody was signed in). */
function historyViewUid(state: unknown): string | null {
  const value = (state as { ddViewUid?: unknown } | null)?.ddViewUid
  return typeof value === "string" ? value : null
}

/**
 * What a screen's history entry records: the {@link View} it is shown with, tagged with the
 * signed-in user. Mutable while its write is queued behind the app's own history traversals, so a
 * change made on the screen meanwhile ({@link patchView}) lands on that entry, not an older view.
 */
type EntryBox = { view: View; uid: string | null; from?: CameFrom | null }

/**
 * Records a screen change in the browser history, with the {@link View} it was shown with so Back
 * and Forward bring back the same record. It keeps the current state's other keys so Next.js's own
 * (its router tree) stay on the entry, and never a sheet's marker. The view is tagged with the
 * signed-in user, so a later user of the same tab never gets it back (see the popstate handler).
 * The write may wait for sheet history (F56): it reads {@link box} when it happens. For a push,
 * the visit being left ({@link left}: its owner key and last recorded view) keeps that view on its
 * own entry: one changed with a sheet open is otherwise only on the sheet's entry.
 */
function writeHistory(
  next: Screen,
  box: EntryBox,
  mode: Exclude<HistoryMode, "none">,
  left: { owner: string | null } & EntryBox,
) {
  if (typeof window === "undefined") return null
  let moved = false
  const write = writeScreenEntry(
    mode,
    () => ({ ddScreen: next, ddView: box.view, ddViewUid: box.uid, ddFrom: box.from ?? null }),
    // Read when the write happens: one that waited before it may have changed the address.
    () => {
      const address = addressFor(next)
      moved = address !== undefined
      return address
    },
    (state) =>
      left.owner !== null && entryOwner(state) === left.owner
        ? { ...(state as Record<string, unknown>), ddView: left.view, ddViewUid: left.uid }
        : null,
  )
  afterSheetHistory(() => {
    if (moved) syncTitle()
  })
  return write
}

/** Whose away mode the Away mode screen shows: yourself (null) or a member an admin picked. */
export type AwayTarget = { userId: string; displayName: string } | null

/**
 * A chore the Board asks Create a chore to start with: the title, and for an event a one-time date
 * and time. Saving or leaving the form returns to {@link returnTo}.
 */
export type ChoreDraft = {
  title: string
  /** A one-time date, and a time ("+" on a calendar day leaves the form's default time). */
  once?: { date: string; time?: string }
  /** Duplicate chore: the chore whose setup the new one starts from ("<Title> (copy)"). */
  copyOf?: string
  returnTo: Screen
}

/** The chore whose history is open; its title shows until the server's arrives. */
export type HistoryChore = { id: string; title: string }

/** Activity stays as it was while one of these is on top of it. */
const keepsActivity = new Set<Screen>(["activity", "chore-history"])

/**
 * Everything a screen reads besides the screen itself: which chore, post, list, tab or person it
 * is showing, and where its back button goes. Kept as one object so every history entry carries
 * all of it, and Back never shows a screen bound to another entry's record.
 */
type View = {
  adminTab: "members" | "chores"
  editingChoreId: string | null
  /** The edit form opens on this step ("Choose who" on a chore that needs someone). */
  editChoreStep: "who" | null
  boardPostId: string | null
  boardPostReturn: Screen
  editingBoardPostId: string | null
  boardTab: "posts" | "lists"
  requestedBoardListId: string | null
  choreDraft: ChoreDraft | null
  awayTarget: AwayTarget
  awayReturn: Screen
  historyChore: HistoryChore | null
  historyReturn: Screen
  notificationReturnScreen: Screen | null
  pendingAccountDeletionUserId: string | null
  trophyTab: "medals" | "titles"
}

const initialView: View = {
  adminTab: "chores",
  editingChoreId: null,
  editChoreStep: null,
  boardPostId: null,
  boardPostReturn: "board",
  editingBoardPostId: null,
  boardTab: "posts",
  requestedBoardListId: null,
  choreDraft: null,
  awayTarget: null,
  awayReturn: "profile",
  historyChore: null,
  historyReturn: "dashboard",
  notificationReturnScreen: null,
  pendingAccountDeletionUserId: null,
  trophyTab: "medals",
}

/**
 * Central client store + navigation. This is the ONLY place that owns app data
 * and mutations. When the Spring Boot backend is wired up, replace the mock
 * seed and the action bodies here (with fetch/mutation calls) — screens consume
 * the context and never need to change.
 */
interface ChoreSyncContextValue {
  state: AppState
  screen: Screen
  adminTab: "members" | "chores"
  editingChoreId: string | null
  /** The step the edit form opens on, if any ("who": choose who does it). */
  editChoreStep: "who" | null
  /** The post Board details shows, and where its back button goes. */
  boardPostId: string | null
  boardPostReturn: Screen
  /** The post the Board form edits; null for a new post. */
  editingBoardPostId: string | null
  /** The Board's Posts | Lists tab, kept while moving between screens. */
  boardTab: "posts" | "lists"
  /** A list the Board should open (Home's Shopping row, a "needed today" notification). */
  requestedBoardListId: string | null
  choreDraft: ChoreDraft | null
  /** Whose away mode is open, and where Back goes. */
  awayTarget: AwayTarget
  awayReturn: Screen
  openAwayMode: (target: AwayTarget, returnTo: Screen) => void
  /** The chore whose history is open, and where Back goes. */
  historyChore: HistoryChore | null
  historyReturn: Screen
  openChoreHistory: (chore: HistoryChore, returnTo: Screen) => void
  /**
   * Activity's search, filters, list and scroll position, kept (in memory only) while a chore's
   * history is open on top of it, and gone once Activity is left.
   */
  keepActivity: (visit: ActivityVisit | null) => void
  keptActivity: () => ActivityVisit | null
  pendingAccountDeletionUserId: string | null
  /** The trophy case's open tab. */
  trophyTab: "medals" | "titles"
  /** Opens the trophy case (a back-button screen over Progress) on {@link tab}. */
  openTrophyCase: (tab?: "medals" | "titles") => void
  /** The main tab the user was last on (default Home). */
  lastMainTab: MainTab
  /**
   * Reloads the app for a screen whose file is gone (a deploy) and comes back to that screen, with
   * the record it shows. False, and nothing happens, if that was already tried for this screen,
   * unless the person asked for it.
   */
  reloadHere: (asked?: boolean) => boolean
  /** A screen the person chose: a new browser history entry, so Back returns here. */
  navigate: (screen: Screen, adminTab?: "members" | "chores") => void
  /** A screen the app moved to by itself (sign-in, guards): replaces the history entry. */
  redirect: (screen: Screen) => void
  /**
   * Leaves a form once it is saved: to {@link screen}, with the form gone from the history, so Back
   * never shows it again but goes to where the person was before. {@link through} is a screen that
   * only led to the form and goes with it.
   */
  finishForm: (
    screen: Screen,
    options?: { adminTab?: "members" | "chores"; boardPostId?: string; through?: Screen },
  ) => void
  beginAccountDeletion: (userId: string) => void
  clearAccountDeletion: () => void
  openNotifications: (returnTo: Screen) => void
  returnFromNotifications: () => void
  editChore: (choreId: string, step?: "who") => void
  /** {@link history} "replace" for an open the app makes by itself (a notification's URL). */
  openBoardPost: (postId: string, returnTo?: Screen, history?: "push" | "replace") => void
  openBoardPostForm: (postId: string | null) => void
  setBoardTab: (tab: "posts" | "lists") => void
  /** The Board on its Lists tab, on {@link listId} when given. */
  openBoardLists: (listId?: string | null, history?: "push" | "replace") => void
  startChoreDraft: (draft: ChoreDraft) => void
  clearChoreDraft: () => void
  /** True if this moved to the screen kept by {@link reloadHere}, for this same person. */
  setCurrentUser: (user: Member) => boolean
  resetUserData: () => void
  markComplete: (choreId: string) => void
  addChore: (chore: Chore) => void
  removeChore: (choreId: string) => void
}

const ChoreSyncContext = createContext<ChoreSyncContextValue | null>(null)

/** Everything below reads {@link value}, e.g. a screen kept on show as it was. */
export function ChoreSyncScope({
  children,
  value,
}: {
  children: React.ReactNode
  value: ChoreSyncContextValue
}) {
  return <ChoreSyncContext.Provider value={value}>{children}</ChoreSyncContext.Provider>
}

export function ChoreSyncProvider({
  children,
  initialScreen = "login",
}: {
  children: React.ReactNode
  initialScreen?: Screen
}) {
  const [state, setState] = useState<AppState>(initialState)
  const [screen, setScreen] = useState<Screen>(initialScreen)
  const [view, setView] = useState<View>(initialView)
  const viewRef = useRef<View>(initialView)
  const [lastMainTab, setLastMainTab] = useState<MainTab>("dashboard")
  /**
   * The signed-in user's id, read when history is written or restored. Null while the store still
   * holds the seed user (nobody signed in, or signed out).
   */
  const userIdRef = useRef<string | null>(null)

  /**
   * Every screen change goes through here, so landing on a main tab by any route (navigate, the
   * Board's Lists, back from Notifications) is remembered for Profile's Back.
   */
  const screenRef = useRef<Screen>(initialScreen)
  /** The shown screen's entry while its write still waits (see {@link EntryBox}). */
  const queuedEntryRef = useRef<{ box: EntryBox; write: ScreenWrite } | null>(null)
  /**
   * The visit the shown screen belongs to: its entry's owner key (see sheet-history). A view is
   * only ever written to that visit's entries, never to another visit of the same screen.
   */
  const ownerRef = useRef<string | null>(null)
  /**
   * The shown screen's view as its entry should keep it: every recorded change, but not a change
   * made with record=false (a draft cleared on the way out, so Back reopens it).
   */
  const recordedViewRef = useRef<View>(initialView)
  /** Where the shown visit was opened from; null when this page doesn't know. */
  const fromRef = useRef<CameFrom | null>(null)
  /**
   * Each visit's latest recorded view, by owner key (see visit-views): Back and Forward restore a
   * visit with it, since its own entry can't be rewritten while history is elsewhere (a change made
   * with a sheet open, then a history-menu jump past the screen). Read from sessionStorage on mount.
   */
  const visitViewsRef = useRef<VisitViews<View> | null>(null)
  const visitViews = useCallback(() => (visitViewsRef.current ??= createVisitViews<View>()), [])

  /**
   * Keeps the current entry's view in step with the shown visit's recorded view, when history is
   * on that visit's entry (or a sheet's above it).
   */
  const syncEntryView = useCallback(() => {
    const owner = ownerRef.current
    if (owner === null || entryOwner(window.history.state) !== owner) return
    window.history.replaceState(
      { ...window.history.state, ddView: recordedViewRef.current, ddViewUid: userIdRef.current },
      "",
    )
  }, [])

  /** Records {@link nextView} on the shown screen's entry: its queued write, or the entry itself. */
  const recordView = useCallback(
    (nextView: View) => {
      if (typeof window === "undefined") return
      recordedViewRef.current = nextView
      if (ownerRef.current !== null) {
        visitViews().set(ownerRef.current, { view: nextView, uid: userIdRef.current })
      }
      const queued = queuedEntryRef.current
      if (queued?.write.pending()) {
        // The screen's entry isn't written yet: it takes this view when it is.
        queued.box.view = nextView
        queued.box.uid = userIdRef.current
        return
      }
      queuedEntryRef.current = null
      afterSheetHistory(syncEntryView)
    },
    [syncEntryView, visitViews],
  )

  const activityVisit = useRef<ActivityVisit | null>(null)
  /** What {@link reloadHere} kept, until the signed-in user is known. */
  const reloadVisit = useRef<ReloadVisit<View> | null>(null)

  const show = useCallback(
    (next: Screen, mode: HistoryMode = "push", patch?: Partial<View>) => {
      const left = {
        owner: ownerRef.current,
        view: recordedViewRef.current,
        uid: userIdRef.current,
      }
      const nextView = patch ? { ...viewRef.current, ...patch } : viewRef.current
      viewRef.current = nextView
      setView(nextView)
      if (mainTabs.has(next)) setLastMainTab(next as MainTab)
      if (mode === "push" && next === screenRef.current) {
        // The same screen again (another chore, another list) updates its entry rather than adding
        // one, and any sheet open on it keeps its own entry.
        recordView(patch ? { ...recordedViewRef.current, ...patch } : recordedViewRef.current)
      } else {
        // A new visit starts from what is shown. Restored (mode "none"), the popstate handler
        // names its visit first.
        recordedViewRef.current = nextView
        queuedEntryRef.current = null
        if (mode !== "none") {
          // A replace ends the visit in that entry: nothing restores it any more.
          if (mode === "replace" && left.owner !== null) visitViews().delete(left.owner)
          if (mode === "push") {
            const before = fromRef.current
            fromRef.current =
              left.owner === null
                ? null
                : {
                    screen: screenRef.current,
                    owner: left.owner,
                    view: left.view,
                    from: before ? { ...before, from: undefined } : undefined,
                  }
          }
          const box: EntryBox = { view: nextView, uid: userIdRef.current, from: fromRef.current }
          const write = writeHistory(next, box, mode, left)
          ownerRef.current = write?.owner ?? null
          if (write?.pending()) queuedEntryRef.current = { box, write }
        }
      }
      if (!keepsActivity.has(next)) activityVisit.current = null
      if (next !== screenRef.current) screenChanges(mode !== "none")
      screenRef.current = next
      setScreen(next)
    },
    [recordView, visitViews],
  )

  /**
   * A change on the current screen (a tab, an account deletion starting): kept on its history
   * entry too, unless {@link record} is false (a change made on the way out of the screen).
   */
  const patchView = useCallback(
    (patch: Partial<View>, record = true) => {
      const nextView = { ...viewRef.current, ...patch }
      viewRef.current = nextView
      setView(nextView)
      // Recorded on top of the last recorded view, so a record=false change stays off the entry.
      if (record) recordView({ ...recordedViewRef.current, ...patch })
    },
    [recordView],
  )

  const navigate = useCallback(
    (next: Screen, nextAdminTab?: "members" | "chores") => {
      show(next, "push", nextAdminTab ? { adminTab: nextAdminTab } : undefined)
    },
    [show],
  )

  const redirect = useCallback((next: Screen) => show(next, "replace"), [show])

  const finishForm = useCallback(
    (
      next: Screen,
      {
        through,
        ...patch
      }: { adminTab?: "members" | "chores"; boardPostId?: string; through?: Screen } = {},
    ) => {
      /** Takes the shown visit's entry out: the one below it is the shown visit from now on. */
      const stepBack = (below: CameFrom) => {
        if (ownerRef.current !== null) visitViews().delete(ownerRef.current)
        retireScreenEntry(below.owner)
        queuedEntryRef.current = null
        ownerRef.current = below.owner
        fromRef.current = below.from ?? null
      }
      if (through && fromRef.current?.screen === through) stepBack(fromRef.current)
      const from = fromRef.current
      const samePost = !patch.boardPostId || patch.boardPostId === from?.view.boardPostId
      // Opened from another screen than it goes to: the form's entry becomes that screen's.
      if (from?.screen !== next || !samePost) {
        show(next, "replace", patch)
        return
      }
      const view = { ...(visitViews().get(from.owner)?.view ?? from.view), ...patch }
      stepBack(from)
      // Shown as opened (from the top), on the entry it already has.
      show(next, "none", view)
      recordView(view)
      screenChanges(true)
    },
    [recordView, show, visitViews],
  )

  // A reload keeps the screen it was on where it can (the route's own screen otherwise), in the
  // same entry: no entry is added. The auth guard then moves on from it if it isn't allowed.
  useLayoutEffect(() => {
    reloadVisit.current ??= takeReloadVisit<View>()
    const start = reloadScreen(historyScreen(window.history.state), initialScreen)
    // A reload with a sheet open leaves that sheet's marker here; the sheet is gone, so drop it.
    window.history.replaceState(
      {
        ...withoutSheetMarker(window.history.state),
        ddScreen: start,
        ddView: viewRef.current,
        ddViewUid: userIdRef.current,
        ddFrom: null,
      },
      "",
    )
    initSheetHistory()
    ownerRef.current = entryOwner(window.history.state)
    // The reloaded visit starts again from the view written above, not one kept from before.
    if (ownerRef.current !== null) visitViews().delete(ownerRef.current)
    if (start !== initialScreen) show(start, "none")
    // Both are fixed for the provider's life, so this runs once, on mount.
  }, [initialScreen, show, visitViews])

  // Back and Forward show the screen their entry was on, with the record it was showing, without
  // adding an entry. The app shell's guard redirects (replacing) if that screen isn't allowed any
  // more. An entry saved for another user (a shared tab after a sign-out) never gives back that
  // user's draft, chore or post: the entry is rewritten with an empty view, and a screen bound to
  // a record moves to its safe parent instead (see refusedRestoreFallback).
  useEffect(() => {
    const onPopState = (event: PopStateEvent) => {
      // Back with a sheet open closes the sheet only (F56). Once history settles on the screen's
      // own entry, that entry takes the view the screen shows now (changed with a sheet open).
      if (handleSheetPop(event.state)) {
        if (sheetHistorySettled() && !queuedEntryRef.current?.write.pending()) syncEntryView()
        return
      }
      const target = historyScreen(event.state)
      if (!target) return
      syncTitle()
      // The entry as sheet history left it: an older entry is stamped with its visit on arrival.
      ownerRef.current = entryOwner(window.history.state)
      // The visit's latest recorded view wins over its entry's, which may be older (see visitViews):
      // the visit the popped entry names, or the one it was just stamped with.
      const owner = entryOwner(event.state) ?? ownerRef.current
      const kept = owner !== null ? visitViews().get(owner) : undefined
      const saved = kept?.view ?? historyView(event.state)
      const savedUid = kept ? kept.uid : historyViewUid(event.state)
      fromRef.current = savedUid === userIdRef.current ? historyFrom(event.state) : null
      if (!saved) {
        show(target, "none")
      } else if (savedUid !== userIdRef.current) {
        show(refusedRestoreFallback[target] ?? target, "replace", initialView)
      } else {
        show(target, "none", { ...initialView, ...saved })
        // Its entry takes that view too, if it was behind.
        if (kept) afterSheetHistory(syncEntryView)
      }
    }
    window.addEventListener("popstate", onPopState)
    return () => window.removeEventListener("popstate", onPopState)
  }, [show, syncEntryView, visitViews])

  const openTrophyCase = useCallback(
    (tab: "medals" | "titles" = "medals") => show("trophy-case", "push", { trophyTab: tab }),
    [show],
  )

  const beginAccountDeletion = useCallback(
    (userId: string) => patchView({ pendingAccountDeletionUserId: userId }),
    [patchView],
  )

  const clearAccountDeletion = useCallback(
    () => patchView({ pendingAccountDeletionUserId: null }),
    [patchView],
  )

  const openNotifications = useCallback(
    (returnTo: Screen) =>
      show("notifications", "push", {
        notificationReturnScreen: validReturnScreens.has(returnTo) ? returnTo : null,
      }),
    [show],
  )

  const returnFromNotifications = useCallback(() => {
    const returnScreen = viewRef.current.notificationReturnScreen
    const target = returnScreen && validReturnScreens.has(returnScreen) ? returnScreen : "dashboard"
    show(target, "push", { notificationReturnScreen: null })
    if (typeof window !== "undefined") {
      const params = new URLSearchParams(window.location.search)
      params.delete("screen")
      params.delete("returnTo")
      const query = params.toString()
      window.history.replaceState(
        window.history.state,
        "",
        query ? `${window.location.pathname}?${query}` : window.location.pathname,
      )
    }
  }, [show])

  const editChore = useCallback(
    (choreId: string, step?: "who") =>
      show("edit-chore", "push", {
        editingChoreId: choreId,
        editChoreStep: step ?? null,
        choreDraft: null,
      }),
    [show],
  )

  const openBoardPost = useCallback(
    (postId: string, returnTo: Screen = "board", history: "push" | "replace" = "push") =>
      show("board-post", history, { boardPostId: postId, boardPostReturn: returnTo }),
    [show],
  )

  const openBoardPostForm = useCallback(
    (postId: string | null) => show("board-post-form", "push", { editingBoardPostId: postId }),
    [show],
  )

  const setBoardTab = useCallback(
    (tab: "posts" | "lists") => patchView({ boardTab: tab }),
    [patchView],
  )

  const openBoardLists = useCallback(
    (listId: string | null = null, history: "push" | "replace" = "push") =>
      show("board", history, { boardTab: "lists", requestedBoardListId: listId }),
    [show],
  )

  const openAwayMode = useCallback(
    (target: AwayTarget, returnTo: Screen) =>
      show("away-mode", "push", { awayTarget: target, awayReturn: returnTo }),
    [show],
  )

  const keepActivity = useCallback((visit: ActivityVisit | null) => {
    activityVisit.current = visit
  }, [])
  const keptActivity = useCallback(() => activityVisit.current, [])

  const openChoreHistory = useCallback(
    (chore: HistoryChore, returnTo: Screen) =>
      show("chore-history", "push", { historyChore: chore, historyReturn: returnTo }),
    [show],
  )

  const startChoreDraft = useCallback(
    (draft: ChoreDraft) => show("create-chore", "push", { choreDraft: draft }),
    [show],
  )

  // Cleared as the form closes: its entry keeps the draft, so Back reopens the same form.
  const clearChoreDraft = useCallback(() => patchView({ choreDraft: null }, false), [patchView])

  const setCurrentUser = useCallback(
    (user: Member) => {
      userIdRef.current = user.id
      setState((s) => ({ ...s, currentUser: user }))
      const visit = reloadVisit.current
      reloadVisit.current = null
      // Only for the same person; anyone else stays where an ordinary reload starts.
      if (visit?.uid !== user.id) return false
      const moves = visit.screen !== screenRef.current
      show(visit.screen, "replace", visit.view)
      return moves
    },
    [show],
  )

  const reloadHere = useCallback((asked = false) => {
    const visit: ReloadVisit<View> = {
      screen: screenRef.current,
      view: viewRef.current,
      uid: userIdRef.current,
    }
    if (asked) keepVisit(visit)
    const kept = asked || keepForReload(visit)
    if (kept) window.location.reload()
    return kept
  }, [])

  const resetUserData = useCallback(() => {
    userIdRef.current = null
    fromRef.current = null
    activityVisit.current = null
    setState(initialState)
    patchView({
      editingChoreId: null,
      boardPostId: null,
      editingBoardPostId: null,
      boardTab: "posts",
      requestedBoardListId: null,
      choreDraft: null,
      awayTarget: null,
      historyChore: null,
      pendingAccountDeletionUserId: null,
    })
  }, [patchView])

  const markComplete = useCallback((choreId: string) => {
    setState((s) => ({
      ...s,
      chores: s.chores.map((c) => (c.id === choreId ? { ...c, status: "completed" } : c)),
    }))
  }, [])

  const addChore = useCallback((chore: Chore) => {
    setState((s) => ({ ...s, chores: [...s.chores, chore] }))
  }, [])

  const removeChore = useCallback((choreId: string) => {
    setState((s) => ({ ...s, chores: s.chores.filter((c) => c.id !== choreId) }))
  }, [])

  const value = useMemo(
    () => ({
      state,
      screen,
      adminTab: view.adminTab,
      editingChoreId: view.editingChoreId,
      editChoreStep: view.editChoreStep,
      boardPostId: view.boardPostId,
      boardPostReturn: view.boardPostReturn,
      editingBoardPostId: view.editingBoardPostId,
      boardTab: view.boardTab,
      requestedBoardListId: view.requestedBoardListId,
      choreDraft: view.choreDraft,
      awayTarget: view.awayTarget,
      awayReturn: view.awayReturn,
      openAwayMode,
      historyChore: view.historyChore,
      historyReturn: view.historyReturn,
      openChoreHistory,
      keepActivity,
      keptActivity,
      pendingAccountDeletionUserId: view.pendingAccountDeletionUserId,
      lastMainTab,
      trophyTab: view.trophyTab,
      openTrophyCase,
      reloadHere,
      navigate,
      redirect,
      finishForm,
      beginAccountDeletion,
      clearAccountDeletion,
      openNotifications,
      returnFromNotifications,
      editChore,
      openBoardPost,
      openBoardPostForm,
      setBoardTab,
      openBoardLists,
      startChoreDraft,
      clearChoreDraft,
      setCurrentUser,
      resetUserData,
      markComplete,
      addChore,
      removeChore,
    }),
    [
      state,
      view,
      screen,
      openAwayMode,
      openChoreHistory,
      keepActivity,
      keptActivity,
      lastMainTab,
      openTrophyCase,
      reloadHere,
      navigate,
      redirect,
      finishForm,
      beginAccountDeletion,
      clearAccountDeletion,
      openNotifications,
      returnFromNotifications,
      editChore,
      openBoardPost,
      openBoardPostForm,
      setBoardTab,
      openBoardLists,
      startChoreDraft,
      clearChoreDraft,
      setCurrentUser,
      resetUserData,
      markComplete,
      addChore,
      removeChore,
    ],
  )

  return <ChoreSyncContext.Provider value={value}>{children}</ChoreSyncContext.Provider>
}

export function useChoreSync() {
  const ctx = useContext(ChoreSyncContext)
  if (!ctx) throw new Error("useChoreSync must be used within a ChoreSyncProvider")
  return ctx
}
