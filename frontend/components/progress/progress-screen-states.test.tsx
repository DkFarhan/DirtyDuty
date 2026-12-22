// @vitest-environment jsdom

import { cleanup, render, screen, within } from "@testing-library/react"
import { afterEach, describe, expect, it } from "vitest"
import {
  createProgressPreviewFixture,
  PREVIEW_VIEWER,
  previewColorFor,
} from "./progress-preview-fixtures"
import { ProgressScreenView } from "./progress-screen-view"
import { TROPHY_NONE } from "./stories/stories-preview-fixtures"
import { TROPHY_EARNED } from "./trophy-preview-fixtures"
import { wallsPreview } from "./walls-preview-fixtures"

afterEach(() => {
  cleanup()
})

function renderScenario(scenario: "solo" | "new-member" | "five", invite?: () => void) {
  const fixture = createProgressPreviewFixture(scenario)
  render(
    <ProgressScreenView
      animateEntrance={false}
      colorFor={previewColorFor}
      household={fixture.household}
      householdName="The Common Room"
      me={fixture.me}
      onInvite={invite}
      onNavigate={() => undefined}
      onOpenProfile={() => undefined}
      onRetry={() => undefined}
      seen={{}}
      state="ready"
      theme="dark"
      timeZone="UTC"
      trophy={scenario === "new-member" ? TROPHY_NONE : TROPHY_EARNED}
      viewerId={PREVIEW_VIEWER}
      viewerName="Alex"
      walls={wallsPreview("awarded")}
    />,
  )
}

describe("Progress tab states", () => {
  it("a solo home swaps the ranking for Better together and has no walls", () => {
    renderScenario("solo", () => undefined)
    expect(screen.getByRole("heading", { name: "Better together" })).toBeTruthy()
    expect(screen.getByRole("button", { name: "Invite a housemate" })).toBeTruthy()
    expect(screen.queryByRole("heading", { name: "This week" })).toBeNull()
    expect(screen.queryByRole("heading", { name: "Wall of Fame" })).toBeNull()
    expect(screen.getByText("In a solo home, the orb follows your own streak.")).toBeTruthy()
    expect(screen.getByText("HOME STREAK")).toBeTruthy()
  })

  it("a housemate who can't invite sees no invite button", () => {
    renderScenario("solo")
    expect(screen.queryByRole("button", { name: "Invite a housemate" })).toBeNull()
  })

  it("a new member's first week shows the empty ranking, medal and history cards", () => {
    renderScenario("new-member")
    expect(screen.getByText("You’re not on the board yet")).toBeTruthy()
    expect(screen.getByText("Your first medal")).toBeTruthy()
    expect(screen.queryByText("Your first medal is close")).toBeNull()
    expect(screen.getByText("Your history starts this week")).toBeTruthy()
    expect(screen.queryByRole("heading", { name: "Better together" })).toBeNull()
  })

  it("a shared home keeps its ranking and walls", () => {
    renderScenario("five")
    expect(screen.getByRole("heading", { name: "This week" })).toBeTruthy()
    expect(screen.getByRole("heading", { name: "Wall of Fame" })).toBeTruthy()
    expect(screen.queryByRole("heading", { name: "Better together" })).toBeNull()
  })

  it("the history strip says Week off, keeps this week apart from a used shield, and draws the shield", () => {
    renderScenario("five")
    const strip = screen.getByRole("list", { name: "Last 12 weeks" })
    const weeks = within(strip).getAllByRole("listitem")
    const off = weeks.find((week) => week.dataset.week === "off")!
    expect(off.getAttribute("aria-label")).toContain("Week off: nothing was yours this week")

    // This week fills by done ÷ counted (4 of 6) and is styled apart from a shield-used week.
    const now = weeks[weeks.length - 1]
    expect(now.dataset.week).toBe("now")
    expect(now.getAttribute("aria-label")).toContain("This week: 4 of 6 done")
    expect(now.style.getPropertyValue("--fill")).toBe(String(4 / 6))
    expect(now.querySelector("svg")).toBeNull()
    const shield = weeks.find((week) => week.dataset.week === "shield")!
    expect(shield.className).not.toBe(now.className)
    expect(shield.querySelector("svg")).not.toBeNull()

    const legend = within(screen.getByRole("list", { name: "Legend" }))
    expect(legend.getByText("Week off")).toBeTruthy()
    expect(legend.getByText("This week")).toBeTruthy()
    expect(legend.queryByText("Away")).toBeNull()
    const shieldKey = legend.getByText("Shield used").querySelector("[data-legend=shield]")
    expect(shieldKey?.querySelector("svg")).not.toBeNull()
  })
})
