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
import { DEFAULT_TITLE } from "@/lib/app-title"
import type { AppState, Chore, Member, Screen } from "./types"
import { initialState } from "./mock-data"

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

/** Signed-out screens a reload keeps, rather than starting again from the route's own screen. */
const restorableScreens = new Set<Screen>(["login", "register", "forgot-password"])

type HistoryMode = "push" | "replace" | "none"

function historyScreen(state: unknown): Screen | null {
  const value = (state as { ddScreen?: unknown } | null)?.ddScreen
  return typeof value === "string" ? (value as Screen) : null
}

/**
 * Where the address bar goes for {@link next}: /reset-password belongs to the reset screen only,
 * so any other screen moves back to "/" (with the default tab title).
 */
function urlFor(next: Screen) {
  if (window.location.pathname.startsWith("/reset-password") && next !== "reset-password") {
    return "/"
  }
  return undefined
}

/**
 * Records a screen change in the browser history: a fresh object, not a copy of
 * history.state, so Next.js adds its own keys and keeps its URL in step.
 */
function writeHistory(next: Screen, mode: Exclude<HistoryMode, "none">) {
  if (typeof window === "undefined") return
  const url = urlFor(next)
  if (mode === "push") window.history.pushState({ ddScreen: next }, "", url)
  else window.history.replaceState({ ddScreen: next }, "", url)
  if (url === "/") document.title = DEFAULT_TITLE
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
  pendingAccountDeletionUserId: string | null
  /** The trophy case's open tab. */
  trophyTab: "medals" | "titles"
  /** Opens the trophy case (a back-button screen over Progress) on {@link tab}. */
  openTrophyCase: (tab?: "medals" | "titles") => void
  /** The main tab the user was last on (default Home). */
  lastMainTab: MainTab
  /** A screen the person chose: a new browser history entry, so Back returns here. */
  navigate: (screen: Screen, adminTab?: "members" | "chores") => void
  /** A screen the app moved to by itself (sign-in, guards): replaces the history entry. */
  redirect: (screen: Screen) => void
  beginAccountDeletion: (userId: string) => void
  clearAccountDeletion: () => void
  openNotifications: (returnTo: Screen) => void
  returnFromNotifications: () => void
  editChore: (choreId: string) => void
  openBoardPost: (postId: string, returnTo?: Screen) => void
  openBoardPostForm: (postId: string | null) => void
  setBoardTab: (tab: "posts" | "lists") => void
  /** The Board on its Lists tab, on {@link listId} when given. */
  openBoardLists: (listId?: string | null) => void
  startChoreDraft: (draft: ChoreDraft) => void
  clearChoreDraft: () => void
  setCurrentUser: (user: Member) => void
  resetUserData: () => void
  markComplete: (choreId: string) => void
  addChore: (chore: Chore) => void
  removeChore: (choreId: string) => void
}

const ChoreSyncContext = createContext<ChoreSyncContextValue | null>(null)

export function ChoreSyncProvider({
  children,
  initialScreen = "login",
}: {
  children: React.ReactNode
  initialScreen?: Screen
}) {
  const [state, setState] = useState<AppState>(initialState)
  const [screen, setScreen] = useState<Screen>(initialScreen)
  const [adminTab, setAdminTab] = useState<"members" | "chores">("chores")
  const [editingChoreId, setEditingChoreId] = useState<string | null>(null)
  const [boardPostId, setBoardPostId] = useState<string | null>(null)
  const [boardPostReturn, setBoardPostReturn] = useState<Screen>("board")
  const [editingBoardPostId, setEditingBoardPostId] = useState<string | null>(null)
  const [boardTab, setBoardTab] = useState<"posts" | "lists">("posts")
  const [requestedBoardListId, setRequestedBoardListId] = useState<string | null>(null)
  const [choreDraft, setChoreDraft] = useState<ChoreDraft | null>(null)
  const [awayTarget, setAwayTarget] = useState<AwayTarget>(null)
  const [awayReturn, setAwayReturn] = useState<Screen>("profile")
  const [notificationReturnScreen, setNotificationReturnScreen] = useState<Screen | null>(null)
  const [pendingAccountDeletionUserId, setPendingAccountDeletionUserId] = useState<string | null>(
    null,
  )
  const [lastMainTab, setLastMainTab] = useState<MainTab>("dashboard")
  const [trophyTab, setTrophyTab] = useState<"medals" | "titles">("medals")

  /**
   * Every screen change goes through here, so landing on a main tab by any route (navigate, the
   * Board's Lists, back from Notifications) is remembered for Profile's Back.
   */
  const screenRef = useRef<Screen>(initialScreen)
  const show = useCallback((next: Screen, mode: HistoryMode = "push") => {
    if (mainTabs.has(next)) setLastMainTab(next as MainTab)
    if (mode === "replace" || (mode === "push" && next !== screenRef.current)) {
      writeHistory(next, mode)
    }
    screenRef.current = next
    setScreen(next)
  }, [])

  const navigate = useCallback(
    (next: Screen, nextAdminTab?: "members" | "chores") => {
      if (nextAdminTab) setAdminTab(nextAdminTab)
      show(next)
    },
    [show],
  )

  const redirect = useCallback((next: Screen) => show(next, "replace"), [show])

  // A reload keeps the signed-out screen it was on (the route's own screen otherwise); the
  // auth guard then moves on from it if the person is signed in.
  useLayoutEffect(() => {
    const restored = historyScreen(window.history.state)
    const start = restored && restorableScreens.has(restored) ? restored : initialScreen
    window.history.replaceState({ ddScreen: start }, "")
    if (start !== initialScreen) show(start, "none")
    // Both are fixed for the provider's life, so this runs once, on mount.
  }, [initialScreen, show])

  // Back and Forward show the screen their entry was on, without adding an entry. The app
  // shell's guard redirects (replacing) if that screen isn't allowed any more.
  useEffect(() => {
    const onPopState = (event: PopStateEvent) => {
      const target = historyScreen(event.state)
      if (target) show(target, "none")
    }
    window.addEventListener("popstate", onPopState)
    return () => window.removeEventListener("popstate", onPopState)
  }, [show])

  const openTrophyCase = useCallback(
    (tab: "medals" | "titles" = "medals") => {
      setTrophyTab(tab)
      show("trophy-case")
    },
    [show],
  )

  const beginAccountDeletion = useCallback((userId: string) => {
    setPendingAccountDeletionUserId(userId)
  }, [])

  const clearAccountDeletion = useCallback(() => {
    setPendingAccountDeletionUserId(null)
  }, [])

  const openNotifications = useCallback(
    (returnTo: Screen) => {
      setNotificationReturnScreen(validReturnScreens.has(returnTo) ? returnTo : null)
      show("notifications")
    },
    [show],
  )

  const returnFromNotifications = useCallback(() => {
    const target =
      notificationReturnScreen && validReturnScreens.has(notificationReturnScreen)
        ? notificationReturnScreen
        : "dashboard"
    setNotificationReturnScreen(null)
    show(target)
    if (typeof window !== "undefined") {
      const params = new URLSearchParams(window.location.search)
      params.delete("screen")
      params.delete("returnTo")
      const query = params.toString()
      window.history.replaceState(
        { ddScreen: target },
        "",
        query ? `${window.location.pathname}?${query}` : window.location.pathname,
      )
    }
  }, [notificationReturnScreen, show])

  const editChore = useCallback(
    (choreId: string) => {
      setEditingChoreId(choreId)
      setChoreDraft(null)
      show("edit-chore")
    },
    [show],
  )

  const openBoardPost = useCallback(
    (postId: string, returnTo: Screen = "board") => {
      setBoardPostId(postId)
      setBoardPostReturn(returnTo)
      show("board-post")
    },
    [show],
  )

  const openBoardPostForm = useCallback(
    (postId: string | null) => {
      setEditingBoardPostId(postId)
      show("board-post-form")
    },
    [show],
  )

  const openBoardLists = useCallback(
    (listId: string | null = null) => {
      setBoardTab("lists")
      setRequestedBoardListId(listId)
      show("board")
    },
    [show],
  )

  const openAwayMode = useCallback(
    (target: AwayTarget, returnTo: Screen) => {
      setAwayTarget(target)
      setAwayReturn(returnTo)
      show("away-mode")
    },
    [show],
  )

  const startChoreDraft = useCallback(
    (draft: ChoreDraft) => {
      setChoreDraft(draft)
      show("create-chore")
    },
    [show],
  )

  const clearChoreDraft = useCallback(() => setChoreDraft(null), [])

  const setCurrentUser = useCallback((user: Member) => {
    setState((s) => ({ ...s, currentUser: user }))
  }, [])

  const resetUserData = useCallback(() => {
    setState(initialState)
    setEditingChoreId(null)
    setBoardPostId(null)
    setEditingBoardPostId(null)
    setBoardTab("posts")
    setRequestedBoardListId(null)
    setChoreDraft(null)
    setAwayTarget(null)
    setPendingAccountDeletionUserId(null)
  }, [])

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
      adminTab,
      editingChoreId,
      boardPostId,
      boardPostReturn,
      editingBoardPostId,
      boardTab,
      requestedBoardListId,
      choreDraft,
      awayTarget,
      awayReturn,
      openAwayMode,
      pendingAccountDeletionUserId,
      lastMainTab,
      trophyTab,
      openTrophyCase,
      navigate,
      redirect,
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
      screen,
      adminTab,
      editingChoreId,
      boardPostId,
      boardPostReturn,
      editingBoardPostId,
      boardTab,
      requestedBoardListId,
      choreDraft,
      awayTarget,
      awayReturn,
      openAwayMode,
      pendingAccountDeletionUserId,
      lastMainTab,
      trophyTab,
      openTrophyCase,
      navigate,
      redirect,
      beginAccountDeletion,
      clearAccountDeletion,
      openNotifications,
      returnFromNotifications,
      editChore,
      openBoardPost,
      openBoardPostForm,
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
