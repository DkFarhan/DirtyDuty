"use client"

import {
  memo,
  useCallback,
  useEffect,
  useLayoutEffect,
  useState,
  useSyncExternalStore,
  type ReactElement,
} from "react"
import { AUTH_OFFLINE_ERROR, useAuth } from "@/lib/auth/auth-context"
import { screenOpened } from "@/lib/chore-sync/reload-visit"
import { startAtTop } from "@/lib/chore-sync/start-at-top"
import { ChoreSyncScope, useChoreSync } from "@/lib/chore-sync/store"
import { useHouseholds } from "@/lib/household/household-context"
import type { Screen } from "@/lib/chore-sync/types"
import { hasUnsavedText, watchTyping } from "@/lib/unsaved-text"
import { useRetryOnReturn } from "@/lib/use-retry-on-return"
import { AppShellError, AppShellLoading } from "./app-shell-status"
import { lazyScreenOf, onScreenLoaded, type LazyScreen } from "./lazy-screen"
import styles from "./screen-slot.module.css"

/** How long a screen's file may take before the app says it's loading. */
const SLOW_AFTER_MS = 700
/** How long the server may take to say it is there. */
const REACH_WAIT_MS = 8000

/** Why the screen isn't there yet: a slow connection, none, or a file a deploy has replaced. */
type Trouble = "slow" | "offline" | "updated"

const OFFLINE_TITLE = "Can’t reach DirtyDuty"
const UPDATED_TITLE = "DirtyDuty was updated"
const UPDATED_MESSAGE = "Reload to open this screen."

let waitingForFile = false
const waitingListeners = new Set<() => void>()

function setWaitingForFile(waiting: boolean) {
  if (waitingForFile === waiting) return
  waitingForFile = waiting
  for (const listener of [...waitingListeners]) listener()
}

function onWaitingChange(listener: () => void) {
  waitingListeners.add(listener)
  return () => void waitingListeners.delete(listener)
}

export const isWaitingForScreen = () => waitingForFile

/** Whether the screen to show is still on its way, with nothing yet to say about it. */
export function useWaitingForScreen() {
  return useSyncExternalStore(onWaitingChange, isWaitingForScreen, () => false)
}

/** An answer from the server itself: a file that failed while it answers is really gone. */
async function serverAnswers() {
  if (!navigator.onLine) return false
  try {
    const answer = await fetch("/robots.txt", {
      cache: "no-store",
      signal: AbortSignal.timeout(REACH_WAIT_MS),
    })
    return answer.ok
  } catch {
    return false
  }
}

/** Fetches {@link screen}'s file and says what is in the way, if anything. */
function useScreenFile(screen: LazyScreen | null, reload: () => boolean) {
  const [trouble, setTrouble] = useState<Trouble | null>(null)
  const [attempt, setAttempt] = useState(0)

  useEffect(() => {
    if (!screen) return
    let current = true
    const slow = window.setTimeout(() => setTrouble("slow"), SLOW_AFTER_MS)
    // A moment later: a screen the app only passes through (sign-in on the way Home) isn't fetched.
    const start = window.setTimeout(() => {
      screen.load().catch(async () => {
        const answers = await serverAnswers()
        if (!current) return
        window.clearTimeout(slow)
        if (!answers) setTrouble("offline")
        else if (hasUnsavedText() || !reload()) setTrouble("updated")
      })
    }, 0)
    return () => {
      current = false
      window.clearTimeout(slow)
      window.clearTimeout(start)
      setTrouble(null)
    }
  }, [attempt, reload, screen])

  const tryAgain = useCallback(() => setAttempt((count) => count + 1), [])
  return { trouble: screen ? trouble : null, tryAgain }
}

function StartAtTop() {
  useLayoutEffect(startAtTop, [])
  return null
}

/** Keeps showing what it showed when {@link held} began. */
const Held = memo(
  function Held({ children }: { held: boolean; children: React.ReactNode }) {
    return children
  },
  (_, next) => next.held,
)

/**
 * Shows the current screen. While its file is on its way, the screen before it stays as it was
 * (with the record it was showing, but out of reach), so nothing goes blank or jumps; at the start,
 * the loading page does.
 */
export function ScreenSlot({ children }: { children: ReactElement }) {
  const app = useChoreSync()
  const lazy = lazyScreenOf(children)
  const loaded = useSyncExternalStore(
    onScreenLoaded,
    () => lazy === null || lazy.isLoaded(),
    () => lazy === null,
  )
  const { trouble, tryAgain } = useScreenFile(loaded ? null : lazy, app.reloadHere)
  // A screen is only kept for the person and household it was opened for: never after signing out.
  const { user } = useAuth()
  const { activeHousehold } = useHouseholds()
  const owner = `${user?.userId ?? ""}/${activeHousehold?.id ?? ""}`
  const [kept, setKept] = useState<{ owner: string; screen: Screen } | null>(null)
  const isScreen = children.type !== AppShellLoading
  const keeps = loaded ? isScreen : kept?.owner === owner
  if (loaded && isScreen) {
    if (kept?.owner !== owner || kept.screen !== app.screen) setKept({ owner, screen: app.screen })
  } else if (kept && !keeps) {
    setKept(null)
  }

  useEffect(watchTyping, [])
  useEffect(() => {
    if (loaded && lazy) screenOpened(app.screen)
  }, [app.screen, lazy, loaded])

  const waiting = !loaded && (trouble === null || trouble === "slow")
  useLayoutEffect(() => {
    setWaitingForFile(waiting)
    return () => setWaitingForFile(false)
  }, [waiting])

  useRetryOnReturn(trouble === "offline", async () => tryAgain())

  const offline = trouble === "offline"
  const goBack = () => {
    if (kept) app.redirect(kept.screen)
  }
  const act = offline ? tryAgain : () => app.reloadHere(true)
  if (!keeps && (offline || trouble === "updated")) {
    return (
      <AppShellError
        message={offline ? AUTH_OFFLINE_ERROR : UPDATED_MESSAGE}
        onRetry={act}
        retryLabel={offline ? "Try again" : "Reload"}
        title={offline ? OFFLINE_TITLE : UPDATED_TITLE}
      />
    )
  }

  return (
    <>
      <div className={styles.slot} inert={!loaded && keeps}>
        <Held held={!loaded && keeps}>
          {/* Before the screen, so a screen that keeps its own place still has the last word. */}
          <StartAtTop key={app.screen} />
          <ChoreSyncScope value={app}>{children}</ChoreSyncScope>
        </Held>
      </div>
      {keeps && trouble === "slow" && (
        <div className={styles.notice} role="status">
          <span aria-hidden="true" className={styles.spinner} />
          <p className={styles.message}>Loading…</p>
        </div>
      )}
      {keeps && trouble && trouble !== "slow" && (
        <div className={styles.notice} role="alert">
          <div className={styles.message}>
            <p className={styles.title}>{offline ? OFFLINE_TITLE : UPDATED_TITLE}</p>
            <p>{offline ? AUTH_OFFLINE_ERROR : UPDATED_MESSAGE}</p>
          </div>
          <div className={styles.actions}>
            <button className={styles.back} onClick={goBack} type="button">
              Go back
            </button>
            <button className={styles.action} onClick={act} type="button">
              {offline ? "Try again" : "Reload"}
            </button>
          </div>
        </div>
      )}
    </>
  )
}
