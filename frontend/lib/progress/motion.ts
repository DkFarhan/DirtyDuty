"use client"

import {
  createContext,
  createElement,
  type ReactNode,
  type RefObject,
  useContext,
  useEffect,
  useState,
  useSyncExternalStore,
} from "react"

const REDUCED_MOTION_QUERY = "(prefers-reduced-motion: reduce)"

function reducedMotionQuery(): MediaQueryList | null {
  if (typeof window === "undefined" || typeof window.matchMedia !== "function") return null
  return window.matchMedia(REDUCED_MOTION_QUERY)
}

/** True when the user asked for reduced motion. Not a hook, so it is safe outside React. */
export function prefersReducedMotion(): boolean {
  return reducedMotionQuery()?.matches ?? false
}

function subscribeReducedMotion(onChange: () => void) {
  const query = reducedMotionQuery()
  if (!query) return () => {}
  query.addEventListener("change", onChange)
  return () => query.removeEventListener("change", onChange)
}

const ForcedReducedMotion = createContext<boolean | null>(null)

/**
 * Forces reduced motion (or full motion) for everything inside, whatever the system setting: the
 * design preview's toggle. Pair it with data-pg-reduced="true" on a wrapper so CSS follows too.
 */
export function ReducedMotionOverride({
  value,
  children,
}: {
  value: boolean
  children: ReactNode
}) {
  return createElement(ForcedReducedMotion.Provider, { value }, children)
}

/** SSR-safe: false on the server and first paint, then follows the media query live. */
export function useReducedMotion(): boolean {
  const forced = useContext(ForcedReducedMotion)
  const media = useSyncExternalStore(subscribeReducedMotion, prefersReducedMotion, () => false)
  return forced ?? media
}

export type HapticKind = "light" | "success" | "strong"

const HAPTIC_PATTERNS: Record<HapticKind, number | number[]> = {
  light: 10,
  success: [12, 40, 18],
  strong: [20, 50, 30],
}

/** Vibrates where supported. A silent no-op on iOS (no navigator.vibrate) and under reduced motion. */
export function haptic(kind: HapticKind): void {
  if (typeof navigator === "undefined" || typeof navigator.vibrate !== "function") return
  if (prefersReducedMotion()) return
  try {
    navigator.vibrate(HAPTIC_PATTERNS[kind])
  } catch {
    // Some browsers throw when vibration is blocked; haptics are optional.
  }
}

/**
 * Sets data-paused="true" on the element while it is off screen or the page is hidden, so CSS
 * ([data-paused=true] { animation-play-state: paused }) stops idle loops that nobody can see.
 */
export function usePauseWhenHidden(ref: RefObject<HTMLElement | null>): void {
  useEffect(() => {
    const element = ref.current
    if (!element) return

    let onScreen = true
    const update = () => {
      const paused = !onScreen || document.visibilityState === "hidden"
      element.dataset.paused = paused ? "true" : "false"
    }

    let observer: IntersectionObserver | undefined
    if (typeof IntersectionObserver === "function") {
      observer = new IntersectionObserver((entries) => {
        onScreen = entries.some((entry) => entry.isIntersecting)
        update()
      })
      observer.observe(element)
    }

    document.addEventListener("visibilitychange", update)
    update()
    return () => {
      observer?.disconnect()
      document.removeEventListener("visibilitychange", update)
    }
  }, [ref])
}

/** Must match --dur-fill in app/motion.css (JS-driven count-ups can't read a CSS token per frame). */
export const FILL_DURATION_MS = 600

/** --ease-settle, cubic-bezier(0.2, 0.8, 0.2, 1), for JS-driven values. */
function settle(t: number) {
  // A close, monotonic approximation of the CSS curve.
  return 1 - Math.pow(1 - t, 3.2)
}

/**
 * A number that counts from {@code from} to {@code to} over --dur-fill, and jumps straight to
 * {@code to} under reduced motion (or when they're equal).
 */
export function useCountUp(to: number, from: number | null): number {
  const reduced = useReducedMotion()
  const [value, setValue] = useState(() => (from === null || reduced ? to : from))
  useEffect(() => {
    if (reduced || from === null || from === to || typeof requestAnimationFrame !== "function") {
      setValue(to)
      return
    }
    let frame = 0
    const start = performance.now()
    const tick = (now: number) => {
      const t = Math.min(1, (now - start) / FILL_DURATION_MS)
      setValue(from + (to - from) * settle(t))
      if (t < 1) frame = requestAnimationFrame(tick)
    }
    frame = requestAnimationFrame(tick)
    return () => cancelAnimationFrame(frame)
  }, [from, to, reduced])
  return value
}

/**
 * For CSS-transitioned fills: renders {@code from} first, then {@code to} on the next frame so the
 * transition runs from the last value seen. Under reduced motion it renders {@code to} at once.
 */
export function useFillFrom(to: number, from: number | null): number {
  const reduced = useReducedMotion()
  const [value, setValue] = useState(() => (from === null || reduced ? to : from))
  useEffect(() => {
    if (reduced || typeof requestAnimationFrame !== "function") {
      setValue(to)
      return
    }
    const frame = requestAnimationFrame(() => setValue(to))
    return () => cancelAnimationFrame(frame)
  }, [to, reduced])
  return value
}
