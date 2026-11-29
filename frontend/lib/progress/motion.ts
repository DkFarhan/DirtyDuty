"use client"

import { type RefObject, useEffect, useSyncExternalStore } from "react"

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

/** SSR-safe: false on the server and first paint, then follows the media query live. */
export function useReducedMotion(): boolean {
  return useSyncExternalStore(subscribeReducedMotion, prefersReducedMotion, () => false)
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
