"use client"

import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from "react"
import { useChoreSync } from "@/lib/chore-sync/store"
import { progressApi, type ProgressMoment } from "./api"
import { completionPoints, mergeMoments } from "./moments"
import { haptic } from "./motion"
import { MAIN_TABS, useProgress } from "./progress-context"

/** The "+N" float: where it starts (the tapped button) and where it drifts to (the header ring). */
export type CompletionFloat = {
  id: number
  points: number
  late: boolean
  from: { x: number; y: number }
  /** The header ring's centre; null when there is none on screen (the float fades in place). */
  to: { x: number; y: number } | null
}

/** What a completion needs for its float: the occurrence's own data. */
export type CompletedOccurrence = {
  id: string
  difficulty?: number | null
  dueAt?: string | null
  completedAt?: string | null
}

type MomentsContextValue = {
  /** Progress is on for this household: floats and moments happen. */
  enabled: boolean
  /** The moment on screen, if any. */
  current: ProgressMoment | null
  /** Closes the current moment and acks it; "progress" then opens the Progress tab. */
  dismiss: (then?: "progress") => void
  float: CompletionFloat | null
  /** Called by the float when its animation ends. */
  endFloat: (id: number) => void
  /** Bumps once per on-time completion, at the ring-pulse beat. */
  pulseTick: number
  /** A completion was tapped: shows the float at once when the card has its points. */
  completionStarted: (occurrence: CompletedOccurrence) => void
  /** The server confirmed it: shows the float now if the card couldn't. */
  completionConfirmed: (occurrence: CompletedOccurrence) => void
  /** The request failed and the card rolled back: a retry may show the float again. */
  completionFailed: (occurrence: Pick<CompletedOccurrence, "id">) => void
}

const noop = () => {}

const OFF: MomentsContextValue = {
  enabled: false,
  current: null,
  dismiss: noop,
  float: null,
  endFloat: noop,
  pulseTick: 0,
  completionStarted: noop,
  completionConfirmed: noop,
  completionFailed: noop,
}

const MomentsContext = createContext<MomentsContextValue>(OFF)

/** Moments and the completion float; without a provider (tests, previews) they're simply off. */
export function useProgressMoments() {
  return useContext(MomentsContext)
}

/** A fixed value, for design previews and tests. */
export function StaticMomentsProvider({
  value,
  children,
}: {
  value: Partial<MomentsContextValue>
  children: React.ReactNode
}) {
  const merged = useMemo(() => ({ ...OFF, ...value }), [value])
  return <MomentsContext.Provider value={merged}>{children}</MomentsContext.Provider>
}

/** The ring pulses 640ms after the tap (motion spec). */
export const RING_PULSE_DELAY_MS = 640
/** A tap this recent is the one that completed the chore. */
const TAP_WINDOW_MS = 1500

function centreOf(rect: DOMRect) {
  return { x: rect.left + rect.width / 2, y: rect.top + rect.height / 2 }
}

/**
 * Whether something else modal is open (a sheet or dialog): moments wait for it to close. Our own
 * layer is marked data-pg-moment and doesn't count.
 */
function useOtherModalOpen(active: boolean) {
  const [open, setOpen] = useState(false)
  useEffect(() => {
    if (!active || typeof MutationObserver !== "function") return
    const check = () =>
      setOpen(
        Boolean(
          document.querySelector(
            '[aria-modal="true"]:not([data-pg-moment]), dialog[open]:not([data-pg-moment])',
          ),
        ),
      )
    check()
    const observer = new MutationObserver(check)
    observer.observe(document.body, {
      subtree: true,
      childList: true,
      attributes: true,
      attributeFilter: ["aria-modal", "open"],
    })
    return () => observer.disconnect()
  }, [active])
  return active && open
}

/**
 * Fetches moments after each /me refresh (which follows every confirmed completion, app open and
 * focus, and a main tab opening), queues them in order and shows one at a time while a main tab is
 * on screen with nothing else open. Each is acked when dismissed; its key is remembered for the
 * session, so it never shows twice even if the ack fails.
 */
export function ProgressMomentsProvider({ children }: { children: React.ReactNode }) {
  const { enabled, me, householdId, viewerId } = useProgress()
  const { screen, navigate } = useChoreSync()
  const [queue, setQueue] = useState<ProgressMoment[]>([])
  const [current, setCurrent] = useState<ProgressMoment | null>(null)
  const [float, setFloat] = useState<CompletionFloat | null>(null)
  const [pulseTick, setPulseTick] = useState(0)
  // Keys shown this session, per viewer and household: another scope can have the same key
  // (level:13, orb:{week}), and going back to a scope doesn't repeat its moments.
  const shownByScope = useRef(new Map<string, Set<string>>())
  const floated = useRef(new Set<string>())
  const lastTap = useRef<{ element: Element; at: number } | null>(null)
  const floatSequence = useRef(0)
  const timers = useRef(new Set<number>())
  // Each occurrence's pending ring pulse, so a failed attempt's pulse can be cancelled.
  const pulseTimers = useRef(new Map<string, number>())
  const scope = enabled && householdId && viewerId ? `${viewerId}:${householdId}` : null
  // The scope now, for confirmations that resolve after the household changed.
  const liveScope = useRef(scope)
  useEffect(() => {
    liveScope.current = scope
  }, [scope])
  const shownFor = useCallback((key: string) => {
    let shown = shownByScope.current.get(key)
    if (!shown) {
      shown = new Set()
      shownByScope.current.set(key, shown)
    }
    return shown
  }, [])

  // Another user or household: nothing queued for the last one carries over.
  useEffect(() => {
    setQueue([])
    setCurrent(null)
    setFloat(null)
  }, [scope])

  useEffect(() => {
    const pending = timers.current
    return () => {
      pending.forEach((timer) => window.clearTimeout(timer))
      pending.clear()
    }
  }, [])

  // Remember the last button tapped: the float rises out of it.
  useEffect(() => {
    if (!enabled) return
    const onClick = (event: MouseEvent) => {
      const target = event.target instanceof Element ? event.target.closest("button") : null
      if (target) lastTap.current = { element: target, at: Date.now() }
    }
    document.addEventListener("click", onClick, true)
    return () => document.removeEventListener("click", onClick, true)
  }, [enabled])

  // Each /me refresh (a new object) is followed by a moments fetch.
  useEffect(() => {
    if (!scope || !householdId || !me) return
    let live = true
    progressApi
      .moments(householdId)
      .then(({ moments }) => {
        if (!live) return
        setQueue((queued) => mergeMoments(queued, moments, shownFor(scope)))
      })
      .catch(() => {
        // Moments are a bonus; the next refresh tries again.
      })
    return () => {
      live = false
    }
  }, [householdId, me, scope, shownFor])

  const onMainTab = (MAIN_TABS as readonly string[]).includes(screen)
  const otherModalOpen = useOtherModalOpen(Boolean(scope))
  const canShow = Boolean(scope) && onMainTab && !otherModalOpen && !float && !current

  useEffect(() => {
    if (!canShow || !scope || queue.length === 0) return
    const [next, ...rest] = queue
    shownFor(scope).add(next.key)
    setQueue(rest)
    setCurrent(next)
  }, [canShow, queue, scope, shownFor])

  const dismiss = useCallback(
    (then?: "progress") => {
      setCurrent((moment) => {
        if (moment && householdId) {
          progressApi.ackMoments(householdId, [moment.key]).catch(() => {
            // Shown already; the key stays remembered for this session.
          })
        }
        return null
      })
      if (then === "progress") navigate("progress")
    },
    [householdId, navigate],
  )

  const showFloat = useCallback((occurrence: CompletedOccurrence, completedAt: string | Date) => {
    const earned = completionPoints(occurrence.difficulty, occurrence.dueAt, completedAt)
    if (!earned) return false
    floated.current.add(occurrence.id)
    const tap = lastTap.current
    const card =
      typeof CSS !== "undefined" && typeof CSS.escape === "function"
        ? document.querySelector(`[data-occurrence-card="${CSS.escape(occurrence.id)}"]`)
        : null
    const anchor =
      tap && Date.now() - tap.at < TAP_WINDOW_MS && tap.element.isConnected ? tap.element : card
    const from = anchor
      ? centreOf(anchor.getBoundingClientRect())
      : { x: window.innerWidth / 2, y: window.innerHeight / 2 }
    const ring = document.querySelector("[data-progress-ring]")
    const id = ++floatSequence.current
    setFloat({
      id,
      points: earned.points,
      late: earned.late,
      from,
      to: ring ? centreOf(ring.getBoundingClientRect()) : null,
    })
    haptic("light")
    if (!earned.late) {
      const timer = window.setTimeout(() => {
        timers.current.delete(timer)
        pulseTimers.current.delete(occurrence.id)
        setPulseTick((tick) => tick + 1)
      }, RING_PULSE_DELAY_MS)
      timers.current.add(timer)
      pulseTimers.current.set(occurrence.id, timer)
    }
    return true
  }, [])

  const completionStarted = useCallback(
    (occurrence: CompletedOccurrence) => {
      if (!scope || floated.current.has(occurrence.id)) return
      showFloat(occurrence, new Date())
    },
    [scope, showFloat],
  )

  const completionConfirmed = useCallback(
    (occurrence: CompletedOccurrence) => {
      if (!scope || liveScope.current !== scope || floated.current.has(occurrence.id)) return
      showFloat(occurrence, occurrence.completedAt ?? new Date())
    },
    [scope, showFloat],
  )

  const completionFailed = useCallback((occurrence: Pick<CompletedOccurrence, "id">) => {
    // A pulse still pending from the failed attempt would add to the retry's own.
    const pulse = pulseTimers.current.get(occurrence.id)
    if (pulse !== undefined) {
      window.clearTimeout(pulse)
      timers.current.delete(pulse)
      pulseTimers.current.delete(occurrence.id)
    }
    floated.current.delete(occurrence.id)
  }, [])

  const endFloat = useCallback((id: number) => {
    setFloat((shownFloat) => (shownFloat?.id === id ? null : shownFloat))
  }, [])

  const value = useMemo<MomentsContextValue>(
    () =>
      scope
        ? {
            enabled: true,
            current,
            dismiss,
            float,
            endFloat,
            pulseTick,
            completionStarted,
            completionConfirmed,
            completionFailed,
          }
        : OFF,
    [
      completionConfirmed,
      completionFailed,
      completionStarted,
      current,
      dismiss,
      endFloat,
      float,
      pulseTick,
      scope,
    ],
  )

  return <MomentsContext.Provider value={value}>{children}</MomentsContext.Provider>
}
