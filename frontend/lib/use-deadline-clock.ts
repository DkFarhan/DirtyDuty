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

/**
 * How long to wait from {@link now}: to the next deadline or household midnight, whichever is
 * first. A deadline at exactly {@link now} counts (it fires straight away, plus the caller's 1 ms).
 */
export function nextTickDelay(now: number, deadlines: readonly number[], timeZone: string) {
  const next = Math.min(nextMidnight(now, timeZone), ...deadlines.filter((at) => at >= now))
  return Math.min(Math.max(0, next - now), MAX_WAIT_MS)
}

/**
 * "Now" for a screen that shows deadlines: re-renders when the next of {@link deadlines} (epoch
 * ms) passes and when the day rolls over at household midnight, so an "Overdue" marker or today's
 * column changes while the screen is open, with no click. One timeout at a time, cleared on
 * unmount.
 */
export function useDeadlineClock(deadlines: readonly number[], timeZone: string) {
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
    // Just past the instant, so the deadline reads as passed when it renders.
    const timer = setTimeout(
      () => setNow(Date.now()),
      nextTickDelay(Date.now(), list, timeZone) + 1,
    )
    return () => clearTimeout(timer)
  }, [key, now, timeZone])

  return now
}
