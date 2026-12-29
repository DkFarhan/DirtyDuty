"use client"

import { useEffect, useRef, useState } from "react"
import { dayKeyIn } from "@/lib/datetime"

/** Longest single wait: a sleeping device can stretch timers, so the clock re-checks hourly. */
const MAX_WAIT_MS = 60 * 60 * 1000

/**
 * The first instant after {@link now} when the calendar day in {@link timeZone} changes (household
 * midnight), found to the minute so daylight-saving days work.
 */
export function nextMidnight(now: number, timeZone: string) {
  const today = dayKeyIn(now, timeZone)
  // Hours first, then minutes: at most ~25 + 60 checks.
  let at = now - (now % 60_000)
  while (dayKeyIn(at + 3_600_000, timeZone) === today) at += 3_600_000
  while (dayKeyIn(at, timeZone) === today) at += 60_000
  return at
}

/** The longest wait setTimeout can hold (about 24 days); after it the clock just waits again. */
const MAX_TIMEOUT_MS = 2 ** 31 - 2

/**
 * How long to wait from {@link now}: to the next deadline or household midnight, whichever is
 * first; null when there is neither. A deadline the screen doesn't show as passed yet counts, even
 * if it passed since {@link rendered}: it fires straight away, plus the caller's 1 ms.
 */
function nextTickDelay(
  now: number,
  rendered: number,
  deadlines: readonly number[],
  timeZone?: string,
) {
  const next = Math.min(
    ...deadlines.filter((at) => at >= rendered),
    timeZone ? nextMidnight(now, timeZone) : Number.POSITIVE_INFINITY,
  )
  if (next === Number.POSITIVE_INFINITY) return null
  return Math.min(Math.max(0, next - now), timeZone ? MAX_WAIT_MS : MAX_TIMEOUT_MS)
}

/**
 * "Now" for a screen that shows deadlines: re-renders when the next of {@link deadlines} (epoch
 * ms) passes and, given a {@link timeZone}, when the day rolls over at household midnight, so an
 * "Overdue" marker or today's column changes while the screen is open, with no click. One timeout
 * at a time, none while the app is in the background (the clock is read again when it comes back),
 * cleared on unmount.
 */
export function useDeadlineClock(deadlines: readonly number[], timeZone?: string) {
  const [now, setNow] = useState(() => Date.now())
  const key = deadlines.join(",")
  const scheduledFor = useRef(key)

  useEffect(() => {
    // New deadlines (e.g. loaded after mount): re-read the clock first, so one that has already
    // passed shows at once; the re-render schedules the next tick.
    if (scheduledFor.current !== key) {
      scheduledFor.current = key
      const current = Date.now()
      if (current !== now) {
        setNow(current)
        return
      }
    }
    const list = key ? key.split(",").map(Number) : []
    let timer: ReturnType<typeof setTimeout> | undefined
    const wait = () => {
      clearTimeout(timer)
      if (document.visibilityState === "hidden") return
      const delay = nextTickDelay(Date.now(), now, list, timeZone)
      // Just past the instant, so the deadline reads as passed when it renders.
      if (delay !== null) timer = setTimeout(() => setNow(Date.now()), delay + 1)
    }
    const onVisibility = () => {
      if (document.visibilityState !== "hidden") setNow(Date.now())
      wait()
    }
    wait()
    document.addEventListener("visibilitychange", onVisibility)
    return () => {
      clearTimeout(timer)
      document.removeEventListener("visibilitychange", onVisibility)
    }
  }, [key, now, timeZone])

  return now
}
