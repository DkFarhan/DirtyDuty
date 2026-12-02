// @vitest-environment jsdom

import { act, cleanup, fireEvent, render, screen } from "@testing-library/react"
import { afterEach, describe, expect, it, vi } from "vitest"
import { progressApi } from "@/lib/progress/api"
import { StaticProgressProvider } from "@/lib/progress/progress-context"
import { createProgressPreviewFixture } from "../progress-preview-fixtures"
import { QuestNudge, QuestNudgeSlot } from "./quest-nudge"
import { QuestsSection } from "./quests-card"
import { NUDGE_PREVIEW, questsPreview } from "./quests-preview-fixtures"

const navigate = vi.fn()
vi.mock("@/lib/chore-sync/store", () => ({ useChoreSync: () => ({ navigate }) }))

afterEach(() => {
  cleanup()
  vi.mocked(progressApi.quests).mockReset()
  navigate.mockReset()
})

describe("QuestsSection", () => {
  it("shows the summary, each quest and the Quest medal mid-week", () => {
    render(<QuestsSection quests={questsPreview("mid")} timeZone="UTC" />)
    const card = screen.getByTestId("quests-card")
    expect(card.textContent).toContain("1 of 3 done")
    expect(card.textContent).toContain("+20 of 70 points")
    expect(screen.getAllByRole("listitem")).toHaveLength(3)
    expect(card.textContent).toContain("The bathroom hasn’t been cleaned in 9 days.")
    // A done quest says when instead of why.
    expect(card.textContent).toContain("Done Wednesday")
    expect(card.textContent).toContain("Quest medal · finish 5 quests")
    expect(card.textContent).toContain("4 / 5")
    expect(screen.getByRole("heading", { name: "Your quests" })).toBeTruthy()
  })

  it("has a light week, an all-done week and a week with no quests", () => {
    render(<QuestsSection quests={questsPreview("light")} timeZone="UTC" />)
    expect(screen.getByTestId("quests-card").textContent).toContain("1 quest this week")
    expect(screen.getByTestId("quests-card").textContent).toContain("up to +20 points")
    cleanup()

    render(<QuestsSection quests={questsPreview("all-done")} timeZone="UTC" />)
    const done = screen.getByTestId("quests-card").textContent
    expect(done).toContain("All 3 done")
    expect(done).toContain("+70 points earned")
    expect(done).toContain("New quests arrive Monday at noon.")
    cleanup()

    render(<QuestsSection quests={questsPreview("none")} timeZone="UTC" />)
    expect(screen.queryByTestId("quests-card")).toBeNull()
    expect(screen.getByTestId("quests-empty").textContent).toContain("No quests this week")
  })
})

describe("Home quest nudge", () => {
  it("names the quest closest to done and what finishing it earns", () => {
    const onOpen = vi.fn()
    render(<QuestNudge onOpen={onOpen} quest={NUDGE_PREVIEW} theme="dark" />)
    const nudge = screen.getByTestId("quest-nudge")
    expect(nudge.textContent).toContain("QUEST · 1 MORE TO GO")
    expect(nudge.textContent).toContain("Bathroom duty")
    expect(nudge.textContent).toContain("One more bathroom chore earns +20")
    fireEvent.click(nudge)
    expect(onOpen).toHaveBeenCalled()
  })

  const progress = {
    me: createProgressPreviewFixture("five").me,
    viewerId: "user-alex",
    householdId: "household-1",
  }

  it("shows with an active quest and opens Progress", async () => {
    vi.mocked(progressApi.quests).mockResolvedValue(questsPreview("mid"))
    render(
      <StaticProgressProvider value={progress}>
        <QuestNudgeSlot theme="light" />
      </StaticProgressProvider>,
    )
    await act(async () => {})
    fireEvent.click(screen.getByTestId("quest-nudge"))
    expect(navigate).toHaveBeenCalledWith("progress")
  })

  it("hides a nudge kept from an earlier Progress week", async () => {
    // /me has moved on to the week of Nov 23, but the quests response is still last week's.
    vi.mocked(progressApi.quests).mockResolvedValue({
      ...questsPreview("mid"),
      week: "2026-11-16",
    })
    render(
      <StaticProgressProvider value={progress}>
        <QuestNudgeSlot theme="light" />
      </StaticProgressProvider>,
    )
    await act(async () => {})
    expect(screen.queryByTestId("quest-nudge")).toBeNull()
  })

  it("is hidden with no active quest, and while Progress is off", async () => {
    vi.mocked(progressApi.quests).mockResolvedValue(questsPreview("all-done"))
    render(
      <StaticProgressProvider value={progress}>
        <QuestNudgeSlot theme="light" />
      </StaticProgressProvider>,
    )
    await act(async () => {})
    expect(screen.queryByTestId("quest-nudge")).toBeNull()
    cleanup()

    render(<QuestNudgeSlot theme="light" />)
    await act(async () => {})
    expect(screen.queryByTestId("quest-nudge")).toBeNull()
    expect(progressApi.quests).toHaveBeenCalledTimes(1)
  })
})
