// @vitest-environment jsdom

import { act, cleanup, render, screen } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { calendarDeadlines, householdToday, isLate } from "@/lib/household/calendar"
import { nextMidnight, useDeadlineClock } from "./use-deadline-clock"

const ZONE = "America/Los_Angeles"
// Mon Dec 14 2026, 7:59 PM in Los Angeles; the chore is due at 8:00 PM.
const START = Date.parse("2026-12-15T03:59:00Z")
const DUE = "2026-12-15T04:00:00Z"

const item = { status: "PENDING" as const, projected: false, dueAt: DUE, date: "2026-12-14" }

/** What the calendar shows for one chore: its marker and the household's today. */
function Probe({ loaded = true }: { loaded?: boolean }) {
  const calendar = { days: loaded ? [{ date: item.date, items: [item] }] : [] }
  const now = useDeadlineClock(calendarDeadlines(calendar as never), ZONE)
  const today = householdToday(ZONE, new Date(now))
  return (
    <p>
      {isLate(item, today, now) ? "Overdue" : "Due"} · {today}
    </p>
  )
}

describe("the calendar's clock", () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.setSystemTime(START)
  })
  afterEach(() => {
    cleanup()
    vi.useRealTimers()
  })

  it("marks a chore Overdue when its deadline passes, and rolls the day at household midnight, with no click", () => {
    render(<Probe />)
    expect(screen.getByText("Due · 2026-12-14")).toBeTruthy()

    act(() => vi.advanceTimersByTime(60_000 + 5))
    expect(screen.getByText("Overdue · 2026-12-14")).toBeTruthy()

    // Midnight in Los Angeles, not in UTC (which passed long ago). The clock re-checks at least
    // hourly, so time moves in hour steps, each rendered before the next.
    for (let hour = 0; hour < 3; hour++) act(() => vi.advanceTimersByTime(60 * 60_000 + 10))
    expect(screen.getByText("Overdue · 2026-12-14")).toBeTruthy()
    act(() => vi.advanceTimersByTime(60 * 60_000 + 10))
    expect(screen.getByText("Overdue · 2026-12-15")).toBeTruthy()
  })

  it("re-reads the clock when deadlines load, so one already passed shows Overdue at once", () => {
    const view = render(<Probe loaded={false} />)
    // The calendar loads two minutes later (no timer has fired): its 8:00 PM chore has passed.
    vi.setSystemTime(START + 2 * 60_000)
    view.rerender(<Probe />)
    expect(screen.getByText("Overdue · 2026-12-14")).toBeTruthy()
  })

  it("keeps one timer and clears it on unmount", () => {
    const view = render(<Probe />)
    expect(vi.getTimerCount()).toBe(1)
    view.unmount()
    expect(vi.getTimerCount()).toBe(0)
  })

  it("without a time zone, waits only for the next deadline: no other timer", () => {
    function Deadlines({ at }: { at: number[] }) {
      return <p>{useDeadlineClock(at) > at[0] ? "Overdue" : "Due"}</p>
    }
    render(<Deadlines at={[START + 5 * 60 * 60_000]} />)
    const timers = vi.spyOn(globalThis, "setTimeout")
    act(() => vi.advanceTimersByTime(5 * 60 * 60_000))
    expect(timers).not.toHaveBeenCalled()
    expect(screen.getByText("Due")).toBeTruthy()
    act(() => vi.advanceTimersByTime(5))
    expect(screen.getByText("Overdue")).toBeTruthy()
    expect(vi.getTimerCount()).toBe(0)
  })

  it("doesn't miss a deadline that passes while the screen is being drawn", () => {
    const slowOnce = vi.fn().mockImplementationOnce(() => void vi.setSystemTime(START + 103))
    function Slow() {
      const now = useDeadlineClock([START + 100])
      slowOnce()
      return <p>{now > START + 100 ? "Overdue" : "Due"}</p>
    }
    render(<Slow />)
    expect(screen.getByText("Due")).toBeTruthy()
    act(() => vi.advanceTimersByTime(1))
    expect(screen.getByText("Overdue")).toBeTruthy()
    expect(vi.getTimerCount()).toBe(0)
  })

  it("stops in the background and catches up when the app comes back", () => {
    const visibility = vi.spyOn(document, "visibilityState", "get")
    const turn = (state: DocumentVisibilityState) => {
      visibility.mockReturnValue(state)
      act(() => void document.dispatchEvent(new Event("visibilitychange")))
    }
    render(<Probe />)
    turn("hidden")
    expect(vi.getTimerCount()).toBe(0)
    act(() => vi.advanceTimersByTime(2 * 60_000))
    expect(screen.getByText("Due · 2026-12-14")).toBeTruthy()
    turn("visible")
    expect(screen.getByText("Overdue · 2026-12-14")).toBeTruthy()
    expect(vi.getTimerCount()).toBe(1)
    visibility.mockRestore()
  })

  it("finds household midnight across a daylight-saving change", () => {
    // Sat Mar 7 2026, noon in Los Angeles; clocks spring forward that night.
    expect(new Date(nextMidnight(Date.parse("2026-03-07T20:00:00Z"), ZONE)).toISOString()).toBe(
      "2026-03-08T08:00:00.000Z",
    )
  })
})
