// @vitest-environment jsdom

import { act, cleanup, fireEvent, render, screen } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { StaticProgressProvider } from "@/lib/progress/progress-context"
import { ThanksProvider } from "@/lib/progress/thanks-context"
import { thanksApi, type ThanksSummary } from "@/lib/progress/thanks"
import { createProgressPreviewFixture } from "../progress-preview-fixtures"
import { ThanksRow } from "./thanks-row"

const SAM = { userId: "user-sam", displayName: "Sam", avatarUrl: null }
const MAYA = { userId: "user-maya", displayName: "Maya", avatarUrl: null }
const ALEX = { userId: "user-alex", displayName: "Alex", avatarUrl: null }

function summary(overrides: Partial<ThanksSummary> = {}): ThanksSummary {
  return {
    sourceType: "COMPLETION",
    sourceId: "completion-1",
    recipient: SAM,
    count: 0,
    senders: [],
    topSticker: null,
    viewerThanked: false,
    viewerSticker: null,
    canThank: true,
    set: "bathroom",
    setName: "Bathroom set",
    stickers: ["sparkling", "lifesaver", "squeaky_clean", "appreciated"],
    ...overrides,
  }
}

const progress = {
  me: createProgressPreviewFixture("five").me,
  viewerId: ALEX.userId,
  viewerName: "Alex",
  householdId: "household-1",
}

function renderRow(value: ThanksSummary) {
  return render(
    <StaticProgressProvider value={progress}>
      <ThanksProvider theme="dark">
        <div data-app-root="">
          <ThanksRow detail="Washroom, done today on time" summary={value} />
        </div>
      </ThanksProvider>
    </StaticProgressProvider>,
  )
}

describe("ThanksRow", () => {
  beforeEach(() => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    vi.spyOn(thanksApi, "today").mockResolvedValue({
      count: 0,
      senders: [],
      sources: [],
      stickers: [],
    })
  })

  afterEach(() => {
    cleanup()
    vi.useRealTimers()
    vi.restoreAllMocks()
  })

  it("shows no Thank button on your own completion", () => {
    renderRow(summary({ recipient: ALEX, canThank: false }))
    expect(screen.queryByRole("button", { name: /thank/i })).toBeNull()
  })

  it("shows who thanked you and the sticker sent most on your own completion", () => {
    renderRow(
      summary({
        recipient: ALEX,
        canThank: false,
        count: 2,
        senders: [SAM, MAYA],
        topSticker: { key: "sparkling", count: 2 },
      }),
    )
    expect(screen.getByText("Sam and Maya thanked you")).toBeTruthy()
    expect(screen.getByLabelText("Sparkling ×2")).toBeTruthy()
  })

  it("thanks optimistically, then rolls back when the send fails", async () => {
    let reject: (error: Error) => void = () => {}
    vi.spyOn(thanksApi, "send").mockReturnValue(
      new Promise((_, fail) => {
        reject = fail
      }),
    )
    renderRow(summary())

    fireEvent.click(screen.getByRole("button", { name: "Thank Sam" }))
    expect(screen.getByRole("dialog", { name: "Thank Sam" })).toBeTruthy()
    fireEvent.click(screen.getByRole("radio", { name: "Lifesaver" }))
    fireEvent.click(screen.getByRole("button", { name: "Send Lifesaver" }))

    expect(thanksApi.send).toHaveBeenCalledWith("household-1", expect.anything(), "lifesaver")
    // The sticker pops, then the sheet goes.
    await act(async () => {
      vi.advanceTimersByTime(500)
    })
    expect(screen.queryByRole("dialog")).toBeNull()
    expect(screen.getByText("Thanked")).toBeTruthy()
    expect(screen.queryByRole("button", { name: "Thank Sam" })).toBeNull()

    await act(async () => {
      reject(new Error("You've already thanked them for this."))
    })
    expect(screen.getByRole("button", { name: "Thank Sam" })).toBeTruthy()
    expect(screen.getByRole("alert").textContent).toContain("already thanked")
  })
})
