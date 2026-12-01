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
  const { current: moment } = useProgressMoments()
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
    </>
  )
}

const me = createProgressPreviewFixture("five").me!

function renderTree() {
  return render(
    <StaticProgressProvider
      value={{ status: "enabled", me, householdId: "house-1", viewerId: "user-a" }}
    >
      <ProgressStoriesProvider>
        <ProgressMomentsProvider>
          <Probe />
        </ProgressMomentsProvider>
      </ProgressStoriesProvider>
    </StaticProgressProvider>,
  )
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
})

describe("ProgressStoriesProvider", () => {
  it("shows the Welcome first, holds the moments behind it, and skips the recap after it", async () => {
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

  it("waits for a main tab before showing a story", async () => {
    nav.screen = "profile"
    vi.mocked(progressApi.welcome).mockResolvedValue(welcomePreview(false))
    const view = renderTree()
    await settle()
    expect(screen.getByTestId("story").textContent).toBe("none")
    expect(screen.getByTestId("moment").textContent).toBe("none")

    nav.screen = "dashboard"
    view.rerender(
      <StaticProgressProvider
        value={{ status: "enabled", me, householdId: "house-1", viewerId: "user-a" }}
      >
        <ProgressStoriesProvider>
          <ProgressMomentsProvider>
            <Probe />
          </ProgressMomentsProvider>
        </ProgressStoriesProvider>
      </StaticProgressProvider>,
    )
    await settle()
    expect(screen.getByTestId("story").textContent).toBe("welcome")
  })
})
