// @vitest-environment jsdom

import { cleanup, fireEvent, render, screen, within } from "@testing-library/react"
import { afterEach, describe, expect, it, vi } from "vitest"
import type { InsightsFunnel } from "@/lib/insights/api"
import {
  formatChange,
  formatMedian,
  HelpAnswersCard,
  InsightsView,
  SecurityCard,
} from "./insights-screen"

const step = (
  key: string,
  count: number,
  pctOfPrevious: number | null,
  pctOfAccount: number | null,
  median: number | null,
) => ({
  key,
  count,
  pctOfPrevious,
  pctOfVisited: null,
  pctOfAccount,
  medianSecondsFromPrevious: median,
})

const sample: InsightsFunnel = {
  days: 30,
  method: "ALL",
  path: "ALL",
  from: "2030-03-02T00:00:00Z",
  to: "2030-04-01T00:00:00Z",
  beforeSignUp: [
    { ...step("visit", 40, null, null, null), pctOfVisited: 1 },
    { ...step("auth_start", 20, 0.5, null, 600), pctOfVisited: 0.5 },
  ],
  visitorsWhoSignedUp: 8,
  steps: [
    step("account_created", 12, null, 1, null),
    step("email_verified", 9, 0.75, 0.75, 3600),
    step("first_household", 9, 1, 0.75, 7200),
    step("first_chore_setup", 6, 0.6667, 0.5, 172800),
    step("first_completion", 3, 0.5, 0.25, 86400),
    step("has_housemate", 4, 1.3333, 0.3333, null),
    step("returned_week", 2, 0.5, 0.1667, 604800),
  ],
  daily: [
    { day: "2030-03-31", signUps: 5, activeUsers: 3 },
    { day: "2030-04-01", signUps: 7, activeUsers: 5 },
  ],
}

function renderView(props: Partial<React.ComponentProps<typeof InsightsView>> = {}) {
  const handlers = { onDays: vi.fn(), onMethod: vi.fn(), onPath: vi.fn(), onRetry: vi.fn() }
  render(
    <InsightsView
      days={30}
      error=""
      funnel={sample}
      method="ALL"
      path="ALL"
      status="ready"
      {...handlers}
      {...props}
    />,
  )
  return handlers
}

describe("Insights", () => {
  afterEach(cleanup)

  it("shows the funnel with counts, drops and medians, and the before-sign-up steps apart", () => {
    const { onDays, onMethod, onPath } = renderView()

    const after = screen.getByRole("region", { name: "After sign-up" })
    const rows = within(after).getAllByRole("listitem")
    expect(rows).toHaveLength(7)
    expect(rows[0].textContent).toContain("Account created")
    expect(rows[0].textContent).toContain("12")
    expect(rows[1].textContent).toContain("Email verified")
    expect(rows[1].textContent).toContain("−25% from previous")
    expect(rows[1].textContent).toContain("~1 hour from previous step")
    expect(rows[3].textContent).toContain("~2 days from previous step")
    expect(rows[3].textContent).toContain("50% of sign-ups")
    expect(rows[5].textContent).toContain("+33% from previous")
    const bar = rows[1].querySelector("span[style]") as HTMLElement
    expect(bar.style.width).toBe("75%")

    const before = screen.getByRole("region", { name: "Before sign-up" })
    expect(within(before).getAllByRole("listitem")).toHaveLength(2)
    expect(before.textContent).toContain("Started sign-up")
    expect(before.textContent).toContain("8 of these browsers were later used to create an account")

    expect(screen.getByRole("region", { name: "Day by day" }).textContent).toContain("12")

    const windowGroup = screen.getByRole("group", { name: "Window" })
    expect(
      within(windowGroup).getByRole("button", { name: "30 days" }).getAttribute("aria-pressed"),
    ).toBe("true")
    fireEvent.click(within(windowGroup).getByRole("button", { name: "90 days" }))
    fireEvent.click(
      within(screen.getByRole("group", { name: "Sign-up" })).getByRole("button", {
        name: "Google",
      }),
    )
    fireEvent.click(
      within(screen.getByRole("group", { name: "Household" })).getByRole("button", {
        name: "Joined",
      }),
    )
    expect(onDays).toHaveBeenCalledWith(90)
    expect(onMethod).toHaveBeenCalledWith("GOOGLE")
    expect(onPath).toHaveBeenCalledWith("JOINED")
  })

  it("has an empty state when nothing happened in the window", () => {
    renderView({
      funnel: {
        ...sample,
        days: 7,
        beforeSignUp: sample.beforeSignUp.map((item) => ({ ...item, count: 0 })),
        visitorsWhoSignedUp: 0,
        steps: sample.steps.map((item) => ({ ...item, count: 0 })),
      },
      days: 7,
    })
    expect(screen.getByRole("heading", { name: "Nothing to show yet" })).toBeTruthy()
    expect(screen.getByText("No visits or sign-ups in the last 7 days.")).toBeTruthy()
    expect(screen.queryByRole("region", { name: "After sign-up" })).toBeNull()
    // Everyone's daily activity still shows when no one new signed up.
    expect(screen.getByRole("region", { name: "Day by day" })).toBeTruthy()
  })

  it("drops the last filter's numbers when this filter's request fails", async () => {
    vi.resetModules()
    const funnel = vi.fn().mockResolvedValueOnce(sample).mockRejectedValueOnce(new Error("down"))
    const csp = vi.fn().mockRejectedValue(new Error("not found"))
    vi.doMock("@/lib/insights/api", () => ({ insightsApi: { funnel, csp, help: csp } }))
    vi.doMock("@/lib/chore-sync/store", () => ({ useChoreSync: () => ({ navigate: vi.fn() }) }))
    const { InsightsScreen } = await import("./insights-screen")
    render(<InsightsScreen />)
    expect(await screen.findByRole("region", { name: "After sign-up" })).toBeTruthy()

    fireEvent.click(
      within(screen.getByRole("group", { name: "Sign-up" })).getByRole("button", {
        name: "Google",
      }),
    )
    expect(await screen.findByRole("alert")).toBeTruthy()
    expect(screen.queryByRole("region", { name: "After sign-up" })).toBeNull()
    expect(funnel).toHaveBeenLastCalledWith(30, "GOOGLE", "ALL")
    vi.doUnmock("@/lib/insights/api")
    vi.doUnmock("@/lib/chore-sync/store")
  })

  it("shows an error with a retry", () => {
    const { onRetry } = renderView({
      funnel: null,
      status: "error",
      error: "Unable to load insights. Please try again.",
    })
    expect(screen.getByRole("alert").textContent).toContain("Unable to load insights")
    fireEvent.click(screen.getByRole("button", { name: "Try again" }))
    expect(onRetry).toHaveBeenCalledOnce()
  })

  it("words medians and changes plainly", () => {
    expect(formatMedian(null)).toBeNull()
    expect(formatMedian(20)).toBe("under a minute")
    expect(formatMedian(600)).toBe("~10 min")
    expect(formatMedian(172800)).toBe("~2 days")
    expect(formatChange(null)).toBeNull()
    expect(formatChange(1)).toBe("No drop from previous")
    expect(formatChange(0.4)).toBe("−60% from previous")
  })

  it("lists the help answers' votes with their reasons, or says there are none", () => {
    const votes = { yes: 1, no: 0, unclear: 0, wrong: 0, notIt: 0 }
    const { rerender } = render(
      <HelpAnswersCard
        help={{
          days: 90,
          answers: [
            { ...votes, answer: "swap-a-turn", no: 4, unclear: 2, notIt: 1 },
            { ...votes, answer: "made-up-by-someone", no: 3 },
            { ...votes, answer: "add-a-chore" },
          ],
        }}
      />,
    )
    const rows = within(screen.getByRole("region", { name: "Help answers" })).getAllByRole(
      "listitem",
    )
    expect(rows.map((row) => row.textContent)).toEqual([
      "How do I swap a turn with someone?4 No · 1 Yes2 unclear · 1 not what they looked for",
      "How do I add a chore?0 No · 1 Yes",
    ])
    rerender(<HelpAnswersCard help={{ days: 90, answers: [] }} />)
    expect(screen.getByText("No votes yet.")).toBeTruthy()
  })

  it("lists the CSP violations browsers reported, or says there are none", () => {
    const csp = {
      reportOnly: true,
      since: "2026-12-20T10:00:00Z",
      total: 3,
      dropped: 0,
      violations: [
        {
          directive: "script-src-elem",
          blockedHost: "inline",
          documentPath: "/",
          count: 3,
          firstSeen: "2026-12-20T10:00:00Z",
          lastSeen: "2026-12-21T10:00:00Z",
        },
      ],
    }
    render(<SecurityCard csp={csp} />)
    const card = screen.getByRole("region", { name: "Security" })
    expect(within(card).getByText(/report-only mode/)).toBeTruthy()
    expect(within(card).getByText("script-src-elem · inline · / · 3×")).toBeTruthy()
    cleanup()

    render(<SecurityCard csp={{ ...csp, total: 0, violations: [] }} />)
    expect(screen.getByText("No violations reported.")).toBeTruthy()
  })
})
