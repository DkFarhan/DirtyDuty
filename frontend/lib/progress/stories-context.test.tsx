// @vitest-environment jsdom

import { act, cleanup, fireEvent, render, screen } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { createProgressPreviewFixture } from "@/components/progress/progress-preview-fixtures"
import {
  recapPreview,
  welcomePreview,
} from "@/components/progress/stories/stories-preview-fixtures"
import { progressApi, type LevelMoment } from "./api"
import { ProgressMomentsProvider, useProgressMoments } from "./moments-context"
import { StaticProgressProvider } from "./progress-context"
import { ProgressStoriesProvider, useProgressStories } from "./stories-context"

const nav = vi.hoisted(() => ({ screen: "dashboard", navigate: vi.fn() }))
vi.mock("@/lib/chore-sync/store", () => ({
  useChoreSync: () => ({ screen: nav.screen, navigate: nav.navigate }),
}))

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

function Probe() {
  const { current: story, finishWelcome, closeRecap } = useProgressStories()
  const { current: moment, dismiss } = useProgressMoments()
  return (
    <>
      <p data-testid="story">{story ? story.kind : "none"}</p>
      <p data-testid="moment">{moment ? moment.key : "none"}</p>
      <button onClick={finishWelcome} type="button">
        Finish welcome
      </button>
      <button onClick={() => closeRecap()} type="button">
        Close recap
      </button>
      <button onClick={() => dismiss()} type="button">
        Dismiss moment
      </button>
    </>
  )
}

const me = createProgressPreviewFixture("five").me!

function tree(current = me) {
  return (
    <StaticProgressProvider
      value={{ status: "enabled", me: current, householdId: "house-1", viewerId: "user-a" }}
    >
      <ProgressStoriesProvider>
        <ProgressMomentsProvider>
          <Probe />
        </ProgressMomentsProvider>
      </ProgressStoriesProvider>
    </StaticProgressProvider>
  )
}

function renderTree() {
  return render(tree())
}

async function settle() {
  await act(async () => {
    await Promise.resolve()
    await Promise.resolve()
  })
}

beforeEach(() => {
  nav.screen = "dashboard"
  nav.navigate.mockReset()
  vi.mocked(progressApi.moments)
    .mockReset()
    .mockResolvedValue({ moments: [level] })
  vi.mocked(progressApi.ackMoments).mockReset().mockResolvedValue(undefined)
  vi.mocked(progressApi.welcome).mockReset()
  vi.mocked(progressApi.welcomeSeen).mockReset().mockResolvedValue(undefined)
  vi.mocked(progressApi.recap).mockReset()
  vi.mocked(progressApi.recapSeen).mockReset().mockResolvedValue(undefined)
})

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

describe("ProgressStoriesProvider", () => {
  it("shows the Welcome first, holds the moments behind it, and skips the recap after it", async () => {
    nav.screen = "progress"
    vi.mocked(progressApi.welcome).mockResolvedValue(welcomePreview(true))
    renderTree()
    await settle()

    expect(screen.getByTestId("story").textContent).toBe("welcome")
    expect(screen.getByTestId("moment").textContent).toBe("none")

    fireEvent.click(screen.getByText("Finish welcome"))
    await settle()

    // Seen with exactly what it showed; Progress opens; the moment comes after, alone.
    expect(progressApi.welcomeSeen).toHaveBeenCalledWith(
      "house-1",
      expect.arrayContaining(["level:12", "medal:flawless:2", "medal:takeovers:1"]),
      "2026-11-16",
    )
    expect(nav.navigate).toHaveBeenCalledWith("progress")
    expect(progressApi.recap).not.toHaveBeenCalled()
    expect(screen.getByTestId("story").textContent).toBe("none")
    expect(screen.getByTestId("moment").textContent).toBe("level:13")
  })

  it("shows the recap when there is no Welcome, then the moments once it closes", async () => {
    vi.mocked(progressApi.welcome).mockResolvedValue({
      show: false,
      start: null,
      medals: null,
      revealMedals: null,
      cabinet: null,
    })
    vi.mocked(progressApi.recap).mockResolvedValue({ recap: recapPreview("CLEAN") })
    renderTree()
    await settle()
    await settle()

    expect(screen.getByTestId("story").textContent).toBe("recap")
    expect(screen.getByTestId("moment").textContent).toBe("none")

    fireEvent.click(screen.getByText("Close recap"))
    await settle()

    expect(progressApi.recapSeen).toHaveBeenCalledWith("house-1", "2026-11-23")
    expect(screen.getByTestId("story").textContent).toBe("none")
    expect(screen.getByTestId("moment").textContent).toBe("level:13")
  })

  it("rechecks the recap after the Welcome, and holds it behind an open moment", async () => {
    nav.screen = "progress"
    vi.mocked(progressApi.welcome).mockResolvedValue(welcomePreview(true))
    const view = renderTree()
    await settle()
    fireEvent.click(screen.getByText("Finish welcome"))
    await settle()
    expect(screen.getByTestId("moment").textContent).toBe("level:13")
    expect(progressApi.recap).not.toHaveBeenCalled()

    // A week closes; more than 10 minutes on, /me refreshes.
    vi.mocked(progressApi.recap).mockResolvedValue({ recap: recapPreview("CLEAN") })
    vi.mocked(progressApi.moments).mockResolvedValue({ moments: [] })
    const later = Date.now() + 11 * 60 * 1000
    vi.spyOn(Date, "now").mockReturnValue(later)
    view.rerender(tree({ ...me }))
    await settle()
    await settle()

    expect(progressApi.recap).toHaveBeenCalledTimes(1)
    // The moment on screen stays alone; the recap follows once it closes.
    expect(screen.getByTestId("story").textContent).toBe("none")
    expect(screen.getByTestId("moment").textContent).toBe("level:13")

    fireEvent.click(screen.getByText("Dismiss moment"))
    await settle()
    expect(screen.getByTestId("story").textContent).toBe("recap")
    expect(screen.getByTestId("moment").textContent).toBe("none")
  })

  it("waits for a main tab before showing the recap", async () => {
    nav.screen = "profile"
    vi.mocked(progressApi.welcome).mockResolvedValue({
      show: false,
      start: null,
      medals: null,
      revealMedals: null,
      cabinet: null,
    })
    vi.mocked(progressApi.recap).mockResolvedValue({ recap: recapPreview("CLEAN") })
    const view = renderTree()
    await settle()
    await settle()
    expect(screen.getByTestId("story").textContent).toBe("none")
    expect(screen.getByTestId("moment").textContent).toBe("none")

    nav.screen = "dashboard"
    view.rerender(tree({ ...me }))
    await settle()
    expect(screen.getByTestId("story").textContent).toBe("recap")
  })

  it("opens the Welcome only on the Progress tab, never by itself on Home or during setup", async () => {
    nav.screen = "create-household"
    vi.mocked(progressApi.welcome).mockResolvedValue(welcomePreview(false))
    const view = renderTree()
    await settle()
    expect(screen.getByTestId("story").textContent).toBe("none")

    // Home: still no Welcome, and it doesn't hold the moments up meanwhile.
    nav.screen = "dashboard"
    view.rerender(tree({ ...me }))
    await settle()
    await settle()
    expect(screen.getByTestId("story").textContent).toBe("none")
    expect(screen.getByTestId("moment").textContent).toBe("level:13")
    fireEvent.click(screen.getByText("Dismiss moment"))
    await settle()

    // The first visit to Progress once it's due.
    nav.screen = "progress"
    view.rerender(tree({ ...me }))
    await settle()
    expect(screen.getByTestId("story").textContent).toBe("welcome")
  })
})
