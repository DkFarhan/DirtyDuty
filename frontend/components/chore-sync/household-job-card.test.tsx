// @vitest-environment jsdom

import { cleanup, fireEvent, render, screen, within } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { createProgressPreviewFixture } from "@/components/progress/progress-preview-fixtures"
import type { HouseholdJobViewModel } from "@/lib/household/household-jobs"
import { StaticProgressProvider } from "@/lib/progress/progress-context"
import { ThanksProvider } from "@/lib/progress/thanks-context"
import { thanksApi, type ThanksSummary } from "@/lib/progress/thanks"
import { HouseholdJobCard } from "./household-job-card"

const KAZI = { userId: "user-kazi", displayName: "Kazi Rahman", avatarUrl: null }
const SAM = { userId: "user-sam", displayName: "Sam", avatarUrl: null }
const ALEX = { userId: "user-alex", displayName: "Alex", avatarUrl: null }

function summary(overrides: Partial<ThanksSummary> = {}): ThanksSummary {
  return {
    sourceType: "COMPLETION",
    sourceId: "completion-1",
    recipient: KAZI,
    count: 0,
    senders: [],
    topSticker: null,
    viewerThanked: false,
    viewerSticker: null,
    canThank: true,
    set: "kitchen",
    setName: "Kitchen set",
    stickers: ["sparkling", "lifesaver", "squeaky_clean", "appreciated"],
    ...overrides,
  }
}

function job(overrides: Partial<HouseholdJobViewModel> = {}): HouseholdJobViewModel {
  return {
    id: "job-1",
    title: "Take out the bins",
    steps: null,
    category: "Household job",
    turnLabel: "Matthew's turn",
    awayNote: null,
    turnInitial: "M",
    yourTurn: false,
    lastDoneLabel: "Last done 2 days ago by Kazi",
    deadlineLabel: null,
    flagLabel: null,
    flagged: false,
    flaggedAt: null,
    overdue: false,
    completeLabel: "I did it",
    canFlag: true,
    reminder: { state: "needs-doing" },
    hasActions: false,
    thanks: summary(),
    thanksDetail: "Take out the bins, done 2 days ago",
    ...overrides,
  } as HouseholdJobViewModel
}

function renderCard(value: HouseholdJobViewModel) {
  return render(
    <StaticProgressProvider
      value={{
        me: createProgressPreviewFixture("five").me,
        viewerId: ALEX.userId,
        viewerName: "Alex",
        householdId: "household-1",
      }}
    >
      <ThanksProvider theme="dark">
        <div data-app-root="">
          <HouseholdJobCard job={value} onComplete={vi.fn()} onFlag={vi.fn()} theme="dark" />
        </div>
      </ThanksProvider>
    </StaticProgressProvider>,
  )
}

function lastDoneLine(label = "Last done 2 days ago by Kazi") {
  return screen.getByText(label).closest("li") as HTMLElement
}

describe("HouseholdJobCard thanks", () => {
  beforeEach(() => {
    vi.spyOn(thanksApi, "today").mockResolvedValue({
      count: 0,
      senders: [],
      sources: [],
      stickers: [],
    })
  })

  afterEach(() => {
    cleanup()
    vi.restoreAllMocks()
  })

  it("puts a compact Thank pill on the Last done line, with no separate thanks row", () => {
    const { container } = renderCard(job())
    const line = lastDoneLine()
    const pill = within(line).getByRole("button", { name: "Thank Kazi" })
    // The visible label stays short; the full name sits with the "by Kazi" text it follows.
    expect(pill.textContent).toBe("Thank")
    // Only the inline thanks, nowhere else on the card (no row under the buttons).
    expect(container.querySelectorAll("[data-thanks]")).toHaveLength(1)
    expect(line.contains(container.querySelector("[data-thanks]"))).toBe(true)

    fireEvent.click(pill)
    expect(screen.getByRole("dialog", { name: "Thank Kazi" })).toBeTruthy()
  })

  it("keeps a long Last done line whole beside the pill, so it wraps instead of cutting", () => {
    const label = "Last done 2 weeks ago by Kazimierz-Alexandria Montgomery-Rahman"
    renderCard(job({ lastDoneLabel: label }))
    const line = lastDoneLine(label)
    // Text and pill are siblings in one wrapping line; the text is never shortened.
    const [text, thanks] = Array.from(line.children)
    expect(text.textContent).toBe(label)
    expect(thanks.getAttribute("data-thanks")).toBe("button")
  })

  it("shows a quiet Thanked once sent", () => {
    renderCard(
      job({
        thanks: summary({ viewerThanked: true, viewerSticker: "lifesaver", canThank: false }),
      }),
    )
    const line = lastDoneLine()
    expect(within(line).queryByRole("button")).toBeNull()
    expect(within(line).getByText("Thanked")).toBeTruthy()
  })

  it("shows the received faces and top sticker inline on the viewer's own completion", () => {
    renderCard(
      job({
        lastDoneLabel: "Last done 2 days ago by you",
        thanks: summary({
          recipient: ALEX,
          canThank: false,
          count: 1,
          senders: [SAM],
          topSticker: { key: "sparkling", count: 1 },
        }),
      }),
    )
    const line = lastDoneLine("Last done 2 days ago by you")
    expect(within(line).getByText("Sam thanked you")).toBeTruthy()
    expect(within(line).getByLabelText("Sparkling ×1")).toBeTruthy()
  })

  it("shows nothing when Progress is off", () => {
    const { container } = renderCard(job({ thanks: null }))
    expect(container.querySelector("[data-thanks]")).toBeNull()
  })
})

describe("HouseholdJobCard deadline (F53)", () => {
  it("shows a deadline set by Needs doing as amber Needs doing, not overdue", () => {
    const { container } = renderCard(job({ deadlineLabel: "Needs doing", needsDoing: true }))
    const card = container.querySelector("[data-household-job]")
    expect(card?.hasAttribute("data-needs-doing")).toBe(true)
    expect(card?.hasAttribute("data-overdue")).toBe(false)
    expect(screen.getByText("Needs doing", { selector: "li" })).toBeTruthy()
  })

  it("keeps Overdue styling for a job that is really late", () => {
    const { container } = renderCard(
      job({ deadlineLabel: "Was due Sat, Nov 14 by 1:00 PM", overdue: true }),
    )
    const card = container.querySelector("[data-household-job]")
    expect(card?.hasAttribute("data-overdue")).toBe(true)
    expect(card?.hasAttribute("data-needs-doing")).toBe(false)
  })
})
