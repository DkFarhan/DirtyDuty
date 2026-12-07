"use client"

import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from "react"
import { useChoreSync } from "@/lib/chore-sync/store"
import { progressApi, type ProgressRecap, type ProgressWelcome } from "./api"
import { useOtherModalOpen } from "./modal-open"
import { MAIN_TABS, useProgress } from "./progress-context"

export type Story =
  { kind: "welcome"; welcome: ProgressWelcome } | { kind: "recap"; recap: ProgressRecap }

type StoriesContextValue = {
  /** The story on screen, if any. */
  current: Story | null
  /**
   * True while the Welcome or the recap is loading, waiting or open: the moments queue waits (the
   * order at app open is Welcome → Monday recap → moments).
   */
  blocking: boolean
  /** Closes the Welcome (finished or skipped): marks it seen and opens Progress. */
  finishWelcome: () => void
  /** Closes the recap: marks it seen; "progress" then opens the Progress tab. */
  closeRecap: (then?: "progress") => void
  /** The moments provider says whether a moment is on screen: a waiting recap holds behind it. */
  reportMoment: (open: boolean) => void
}

const OFF: StoriesContextValue = {
  current: null,
  blocking: false,
  finishWelcome: () => {},
  closeRecap: () => {},
  reportMoment: () => {},
}

const StoriesContext = createContext<StoriesContextValue>(OFF)

/** The Welcome and recap; without a provider (tests, previews) they're simply off. */
export function useProgressStories() {
  return useContext(StoriesContext)
}

/** A fixed value, for design previews and tests. */
export function StaticStoriesProvider({
  value,
  children,
}: {
  value: Partial<StoriesContextValue>
  children: React.ReactNode
}) {
  const merged = useMemo(() => ({ ...OFF, ...value }), [value])
  return <StoriesContext.Provider value={merged}>{children}</StoriesContext.Provider>
}

/** What the Welcome showed, in the moments ack format, so only that is marked seen. */
export function welcomeKeys(welcome: ProgressWelcome): string[] {
  return [
    ...(welcome.start ? [`level:${welcome.start.level}`] : []),
    ...(welcome.medals ?? []).map((medal) => `medal:${medal.key}:${medal.tier}`),
  ]
}

/** How often a refresh may ask for a recap again (the week can close while the app is open). */
const RECAP_RECHECK_MS = 10 * 60 * 1000

/**
 * At app open (per viewer and household): asks for the Welcome, and only once it's seen (or there
 * is none) for the Monday recap. The one that applies waits for a main tab with no sheet or dialog
 * open, then shows; closing it marks it seen. The moments queue reads `blocking` and waits behind
 * both. Each story is remembered for the session, so a failed seen-request never shows it twice.
 */
export function ProgressStoriesProvider({ children }: { children: React.ReactNode }) {
  const { enabled, me, householdId, viewerId } = useProgress()
  const { screen, navigate } = useChoreSync()
  const scope = enabled && householdId && viewerId ? `${viewerId}:${householdId}` : null
  // What this scope still has to resolve: "welcome" → asking for it; "recap" → asking for that;
  // "done" → nothing left until a later recheck.
  const [phase, setPhase] = useState<{ scope: string; step: "welcome" | "recap" | "done" } | null>(
    null,
  )
  const [pending, setPending] = useState<{ scope: string; story: Story } | null>(null)
  const [current, setCurrent] = useState<{ scope: string; story: Story } | null>(null)
  const shown = useRef(new Set<string>())
  // When each scope last had a recap answer handled (or finished its Welcome).
  const lastRecapCheck = useRef(new Map<string, number>())
  const [momentOpen, setMomentOpen] = useState(false)

  // A new scope starts from the Welcome; nothing from the last one carries over.
  useEffect(() => {
    setPhase(scope ? { scope, step: "welcome" } : null)
    setPending(null)
    setCurrent(null)
  }, [scope])

  const step = phase && phase.scope === scope ? phase.step : null

  // 1. The Welcome, once /me says Progress is on here.
  useEffect(() => {
    if (!scope || !householdId || !me || step !== "welcome") return
    let live = true
    progressApi
      .welcome(householdId)
      .then((welcome) => {
        if (!live) return
        const key = `${scope}:welcome`
        if (welcome.show && welcome.start && !shown.current.has(key)) {
          setPending({ scope, story: { kind: "welcome", welcome } })
          setPhase({ scope, step: "done" })
        } else {
          setPhase({ scope, step: "recap" })
        }
      })
      .catch(() => {
        // An older backend or a blip: go on to the recap.
        if (live) setPhase({ scope, step: "recap" })
      })
    return () => {
      live = false
    }
  }, [householdId, me, scope, step])

  // 2. The recap, then again on a later refresh at most every 10 minutes.
  useEffect(() => {
    if (!scope || !householdId || !me) return
    const due =
      step === "recap" ||
      (step === "done" &&
        !pending &&
        !current &&
        Date.now() - (lastRecapCheck.current.get(scope) ?? 0) > RECAP_RECHECK_MS &&
        lastRecapCheck.current.has(scope))
    if (!due) return
    let live = true
    // Counted only once its answer is handled: a request a refresh cancels doesn't throttle the next.
    progressApi
      .recap(householdId)
      .then(({ recap }) => {
        if (!live) return
        lastRecapCheck.current.set(scope, Date.now())
        if (recap && !shown.current.has(`${scope}:recap:${recap.weekStart}`)) {
          setPending({ scope, story: { kind: "recap", recap } })
        }
        setPhase({ scope, step: "done" })
      })
      .catch(() => {
        if (!live) return
        lastRecapCheck.current.set(scope, Date.now())
        setPhase({ scope, step: "done" })
      })
    return () => {
      live = false
    }
    // `me` changes on every refresh (focus, tab change, completion): that's the recheck trigger.
  }, [current, householdId, me, pending, scope, step])

  const onMainTab = (MAIN_TABS as readonly string[]).includes(screen)
  const otherModalOpen = useOtherModalOpen(Boolean(scope))
  const waiting = pending && pending.scope === scope ? pending.story : null
  const showing = current && current.scope === scope ? current.story : null

  // The Welcome introduces Progress, so it opens there (the first visit once it's due), never by
  // itself over Home or setup; the recap opens on any main tab.
  const waitingPlace = waiting?.kind === "welcome" ? screen === "progress" : onMainTab
  useEffect(() => {
    // One story or moment at a time: a recap that arrives while a moment is up waits for it.
    if (!scope || !waiting || showing || !waitingPlace || otherModalOpen || momentOpen) return
    shown.current.add(
      waiting.kind === "welcome" ? `${scope}:welcome` : `${scope}:recap:${waiting.recap.weekStart}`,
    )
    setCurrent({ scope, story: waiting })
    setPending(null)
  }, [momentOpen, otherModalOpen, scope, showing, waiting, waitingPlace])

  const finishWelcome = useCallback(() => {
    setCurrent((open) => {
      if (open?.story.kind === "welcome" && householdId) {
        progressApi
          .welcomeSeen(householdId, welcomeKeys(open.story.welcome), open.story.welcome.week)
          .catch(() => {
            // Shown already; remembered for this session.
          })
      }
      return null
    })
    // No recap right after the Welcome, but its recheck clock starts now: a later week shows.
    if (scope) lastRecapCheck.current.set(scope, Date.now())
    navigate("progress")
  }, [householdId, navigate, scope])

  const closeRecap = useCallback(
    (then?: "progress") => {
      setCurrent((open) => {
        if (open?.story.kind === "recap" && householdId) {
          progressApi.recapSeen(householdId, open.story.recap.weekStart).catch(() => {
            // Shown already; remembered for this session.
          })
        }
        return null
      })
      if (then === "progress") navigate("progress")
    },
    [householdId, navigate],
  )

  const value = useMemo<StoriesContextValue>(
    () =>
      scope
        ? {
            current: showing,
            // A Welcome waiting for the Progress tab doesn't hold up moments elsewhere.
            blocking:
              step === "welcome" ||
              step === "recap" ||
              (Boolean(waiting) && (waiting?.kind !== "welcome" || waitingPlace)) ||
              Boolean(showing),
            finishWelcome,
            closeRecap,
            reportMoment: setMomentOpen,
          }
        : OFF,
    [closeRecap, finishWelcome, scope, showing, step, waiting, waitingPlace],
  )

  return <StoriesContext.Provider value={value}>{children}</StoriesContext.Provider>
}
