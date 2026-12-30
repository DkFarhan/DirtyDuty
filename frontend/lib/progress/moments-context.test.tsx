// @vitest-environment jsdom

import { act, cleanup, fireEvent, render, screen } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { createProgressPreviewFixture } from "@/components/progress/progress-preview-fixtures"
import { HeaderProgressRing } from "@/components/progress/header-ring"
import { CompletionFloatLayer } from "@/components/progress/moments/completion-float"
import { progressApi, type LevelMoment, type OrbUnlockedMoment, type ProgressMe } from "./api"
import {
  ProgressMomentsProvider,
  StaticMomentsProvider,
  useProgressMoments,
  type CompletedOccurrence,
} from "./moments-context"
import { StaticProgressProvider } from "./progress-context"

const nav = vi.hoisted(() => ({ screen: "dashboard", navigate: vi.fn() }))
vi.mock("@/lib/chore-sync/store", () => ({
  useChoreSync: () => ({ screen: nav.screen, navigate: nav.navigate }),
}))

const orb: OrbUnlockedMoment = {
  type: "ORB_UNLOCKED",
  key: "orb:2026-11-16",
  orb: "unbroken",
  weeks: 8,
  shieldEarned: true,
  nextOrb: "ironclad",
  weeksToNextOrb: 4,
}

const level: LevelMoment = {
  type: "LEVEL_UP",
  key: "level:13",
  fromLevel: 12,
  toLevel: 13,
  rank: "Regular",
  previousRank: "Regular",
  nextRank: { name: "Veteran", level: 15 },
  ringTier: 0,
  previousRingTier: 0,
  pointsThisWeek: 140,
  pointsToNext: 580,
}

/** The confirm callback from the latest render, so a test can call one from an earlier scope. */
const captured: { confirm: ((occurrence: CompletedOccurrence) => void) | null } = { confirm: null }

function Probe() {
  const { current, dismiss, completionStarted, completionConfirmed, completionFailed, pulseTick } =
    useProgressMoments()
  return (
    <>
      <p data-testid="current">{current ? current.key : "none"}</p>
      <p data-testid="pulse">{pulseTick}</p>
      <button onClick={() => dismiss()} type="button">
        Dismiss
      </button>
      <button
        onClick={() =>
          completionStarted({
            id: "late-1",
            difficulty: 3,
            // Moved to a later day when it was already overdue.
            dueAt: "2999-01-01T00:00:00Z",
            lateFrom: "2020-01-01T00:00:00Z",
          })
        }
        type="button"
      >
        Complete late
      </button>
      <button
        onClick={() => completionStarted({ id: "on-time-1", difficulty: 3, dueAt: null })}
        type="button"
      >
        Complete on time
      </button>
      <button onClick={() => completionFailed({ id: "on-time-1" })} type="button">
        Roll back
      </button>
      <button onClick={() => (captured.confirm = completionConfirmed)} type="button">
        Capture confirm
      </button>
    </>
  )
}

function tree(
  me: ProgressMe | null,
  status: "enabled" | "disabled" = "enabled",
  householdId = "house-1",
) {
  return (
    <StaticProgressProvider
      value={{ status, me, householdId, viewerId: "user-a", viewerName: "Ana" }}
    >
      <ProgressMomentsProvider>
        <Probe />
        <CompletionFloatLayer />
      </ProgressMomentsProvider>
    </StaticProgressProvider>
  )
}

const baseMe = createProgressPreviewFixture("five").me!

beforeEach(() => {
  nav.screen = "dashboard"
  vi.mocked(progressApi.moments).mockReset()
  vi.mocked(progressApi.ackMoments).mockReset()
  vi.mocked(progressApi.ackMoments).mockResolvedValue(undefined)
})

afterEach(() => {
  cleanup()
  vi.useRealTimers()
})

describe("ProgressMomentsProvider", () => {
  it("shows one moment at a time in order, acks each on dismiss and never repeats one", async () => {
    vi.mocked(progressApi.moments).mockResolvedValue({ moments: [level, orb] })
    const { rerender } = render(tree(baseMe))

    expect(await screen.findByText("orb:2026-11-16")).toBeTruthy()
    fireEvent.click(screen.getByText("Dismiss"))
    expect(progressApi.ackMoments).toHaveBeenCalledWith("house-1", ["orb:2026-11-16"])
    expect(await screen.findByText("level:13")).toBeTruthy()

    // The ack for the level fails, and the next /me refresh still returns both.
    vi.mocked(progressApi.ackMoments).mockRejectedValue(new Error("offline"))
    fireEvent.click(screen.getByText("Dismiss"))
    await act(async () => rerender(tree({ ...baseMe })))

    expect(progressApi.moments).toHaveBeenCalledTimes(2)
    expect(screen.getByTestId("current").textContent).toBe("none")
  })

  it("waits while the screen isn't a main tab", async () => {
    nav.screen = "create-chore"
    vi.mocked(progressApi.moments).mockResolvedValue({ moments: [level] })
    const { rerender } = render(tree(baseMe))
    await act(async () => {})
    expect(screen.getByTestId("current").textContent).toBe("none")

    nav.screen = "my-chores"
    await act(async () => rerender(tree({ ...baseMe })))
    expect(screen.getByTestId("current").textContent).toBe("level:13")
  })

  it("shows a late completion as '+N · late' with no ring pulse, an on-time one with a pulse", async () => {
    vi.useFakeTimers()
    vi.mocked(progressApi.moments).mockResolvedValue({ moments: [] })
    render(tree(baseMe))

    fireEvent.click(screen.getByText("Complete late"))
    expect(screen.getByText("+15 · late")).toBeTruthy()
    await act(async () => vi.advanceTimersByTime(1000))
    expect(screen.getByTestId("pulse").textContent).toBe("0")
    expect(screen.queryByText("+15 · late")).toBeNull()

    fireEvent.click(screen.getByText("Complete on time"))
    expect(screen.getByText("+30")).toBeTruthy()
    await act(async () => vi.advanceTimersByTime(700))
    expect(screen.getByTestId("pulse").textContent).toBe("1")
  })

  it("does nothing with Progress off: no float and no moment requests", async () => {
    render(tree(null, "disabled"))
    fireEvent.click(screen.getByText("Complete on time"))
    await act(async () => {})

    expect(screen.queryByText("+30")).toBeNull()
    expect(progressApi.moments).not.toHaveBeenCalled()
  })

  it("shows the float again on a retry after a failed completion", async () => {
    vi.useFakeTimers()
    vi.mocked(progressApi.moments).mockResolvedValue({ moments: [] })
    render(tree(baseMe))

    fireEvent.click(screen.getByText("Complete on time"))
    expect(screen.getByText("+30")).toBeTruthy()
    await act(async () => vi.advanceTimersByTime(1000))
    expect(screen.queryByText("+30")).toBeNull()

    // Without the rollback a second tap is ignored; after it, the retry floats again.
    fireEvent.click(screen.getByText("Complete on time"))
    expect(screen.queryByText("+30")).toBeNull()
    fireEvent.click(screen.getByText("Roll back"))
    fireEvent.click(screen.getByText("Complete on time"))
    expect(screen.getByText("+30")).toBeTruthy()
  })

  it("pulses the ring once when a failed on-time completion is retried before the pulse", async () => {
    vi.useFakeTimers()
    vi.mocked(progressApi.moments).mockResolvedValue({ moments: [] })
    render(tree(baseMe))

    fireEvent.click(screen.getByText("Complete on time"))
    await act(async () => vi.advanceTimersByTime(100))
    fireEvent.click(screen.getByText("Roll back"))
    fireEvent.click(screen.getByText("Complete on time"))
    await act(async () => vi.advanceTimersByTime(2000))

    expect(screen.getByTestId("pulse").textContent).toBe("1")
  })

  it("keeps shown keys per household, and each household's history when switching back", async () => {
    vi.mocked(progressApi.moments).mockResolvedValue({ moments: [level] })
    const { rerender } = render(tree(baseMe))
    expect(await screen.findByText("level:13")).toBeTruthy()
    fireEvent.click(screen.getByText("Dismiss"))

    // Another household with its own unseen level:13 still shows it.
    await act(async () => rerender(tree({ ...baseMe }, "enabled", "house-2")))
    expect(await screen.findByText("level:13")).toBeTruthy()
    fireEvent.click(screen.getByText("Dismiss"))

    // Back in the first household, its moment doesn't repeat.
    await act(async () => rerender(tree({ ...baseMe }, "enabled", "house-1")))
    expect(screen.getByTestId("current").textContent).toBe("none")
  })

  it("ignores a confirmation that resolves after the household changed", async () => {
    vi.mocked(progressApi.moments).mockResolvedValue({ moments: [] })
    const { rerender } = render(tree(baseMe))
    fireEvent.click(screen.getByText("Capture confirm"))
    await act(async () => rerender(tree({ ...baseMe }, "enabled", "house-2")))

    act(() => captured.confirm?.({ id: "late-confirm", difficulty: 3, dueAt: null }))
    expect(screen.queryByText("+30")).toBeNull()
  })
})

describe("HeaderProgressRing pulse", () => {
  function ring(pulseTick: number) {
    return (
      <StaticProgressProvider value={{ status: "enabled", me: baseMe, viewerId: "user-a" }}>
        <StaticMomentsProvider value={{ pulseTick }}>
          <HeaderProgressRing />
        </StaticMomentsProvider>
      </StaticProgressProvider>
    )
  }
  const pulse = () => document.querySelector("[data-progress-ring] span[data-pg-motion]")

  it("pulses only for a completion that lands while the ring is mounted", () => {
    // A tick from an earlier completion (another screen) doesn't replay on mount.
    const { rerender } = render(ring(1))
    expect(pulse()).toBeNull()

    rerender(ring(2))
    expect(pulse()).not.toBeNull()
  })
})
