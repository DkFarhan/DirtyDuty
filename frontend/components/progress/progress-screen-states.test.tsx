// @vitest-environment jsdom

import { cleanup, fireEvent, render, screen, within } from "@testing-library/react"
import { afterEach, describe, expect, it } from "vitest"
import {
  createProgressPreviewFixture,
  PREVIEW_VIEWER,
  previewColorFor,
} from "./progress-preview-fixtures"
import { ProgressScreenView, type ProgressScreenViewProps } from "./progress-screen-view"
import { TROPHY_NONE } from "./stories/stories-preview-fixtures"
import { TROPHY_EARNED } from "./trophy-preview-fixtures"
import { wallsPreview } from "./walls-preview-fixtures"

afterEach(() => {
  cleanup()
})

function viewProps(
  scenario: "solo" | "new-member" | "five",
  invite?: () => void,
): ProgressScreenViewProps {
  const fixture = createProgressPreviewFixture(scenario)
  return {
    animateEntrance: false,
    colorFor: previewColorFor,
    household: fixture.household,
    householdName: "The Common Room",
    me: fixture.me,
    onInvite: invite,
    onNavigate: () => undefined,
    onOpenProfile: () => undefined,
    onRetry: () => undefined,
    seen: {},
    state: "ready",
    theme: "dark",
    timeZone: "UTC",
    trophy: scenario === "new-member" ? TROPHY_NONE : TROPHY_EARNED,
    viewerId: PREVIEW_VIEWER,
    viewerName: "Alex",
    walls: wallsPreview("awarded"),
  }
}

function renderScenario(scenario: "solo" | "new-member" | "five", invite?: () => void) {
  return render(<ProgressScreenView {...viewProps(scenario, invite)} />)
}

function openTab(name: "This week" | "Trophies" | "History") {
  fireEvent.click(screen.getByRole("tab", { name }))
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
    expect(screen.queryByRole("heading", { name: "Better together" })).toBeNull()
    openTab("Trophies")
    expect(screen.getByText("Your first medal")).toBeTruthy()
    expect(screen.queryByText("Your first medal is close")).toBeNull()
    openTab("History")
    expect(screen.getByText("Your history starts this week")).toBeTruthy()
  })

  it("a shared home keeps its ranking and walls", () => {
    renderScenario("five")
    expect(screen.getByRole("heading", { name: "This week" })).toBeTruthy()
    expect(screen.queryByRole("heading", { name: "Better together" })).toBeNull()
    openTab("History")
    expect(screen.getByRole("heading", { name: "Wall of Fame" })).toBeTruthy()
  })

  it("the history strip says Week off, keeps this week apart from a used shield, and draws the shield", () => {
    renderScenario("five")
    openTab("History")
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

describe("Progress tabs", () => {
  it("is a tablist of This week, Trophies and History that opens on This week", () => {
    renderScenario("five")
    const tablist = screen.getByRole("tablist", { name: "Progress" })
    const tabs = within(tablist).getAllByRole("tab")
    expect(tabs.map((tab) => tab.textContent)).toEqual(["This week", "Trophies", "History"])
    expect(tabs.map((tab) => tab.getAttribute("aria-selected"))).toEqual(["true", "false", "false"])
    expect(tabs.map((tab) => tab.tabIndex)).toEqual([0, -1, -1])
    const panel = screen.getByRole("tabpanel")
    expect(panel.getAttribute("aria-labelledby")).toBe(tabs[0].id)
    expect(tabs[0].getAttribute("aria-controls")).toBe(panel.id)
  })

  it("moves with the arrow keys, Home and End, wrapping, and focuses the new tab", () => {
    renderScenario("five")
    const tablist = screen.getByRole("tablist", { name: "Progress" })
    const tab = (name: string) => screen.getByRole("tab", { name })
    tab("This week").focus()
    fireEvent.keyDown(tablist, { key: "ArrowRight" })
    expect(tab("Trophies").getAttribute("aria-selected")).toBe("true")
    expect(document.activeElement).toBe(tab("Trophies"))
    fireEvent.keyDown(tablist, { key: "End" })
    expect(document.activeElement).toBe(tab("History"))
    fireEvent.keyDown(tablist, { key: "ArrowRight" })
    expect(tab("This week").getAttribute("aria-selected")).toBe("true")
    fireEvent.keyDown(tablist, { key: "ArrowLeft" })
    expect(tab("History").getAttribute("aria-selected")).toBe("true")
    fireEvent.keyDown(tablist, { key: "Home" })
    expect(document.activeElement).toBe(tab("This week"))
    expect(screen.getByRole("tabpanel").getAttribute("aria-labelledby")).toBe(tab("This week").id)
  })

  it("adds no browser history entries, and opens on This week again when remounted", () => {
    const before = window.history.length
    const { unmount } = renderScenario("five")
    openTab("History")
    openTab("Trophies")
    expect(window.history.length).toBe(before)
    unmount()
    renderScenario("five")
    expect(screen.getByRole("tab", { name: "This week" }).getAttribute("aria-selected")).toBe(
      "true",
    )
  })

  it("splits the sections: This week, then Trophies with Records, then History", () => {
    renderScenario("five")
    expect(screen.getByRole("region", { name: "Your streak" })).toBeTruthy()
    expect(screen.getByRole("region", { name: "House streak" })).toBeTruthy()
    expect(screen.getByRole("heading", { name: "This week" })).toBeTruthy()
    expect(screen.queryByRole("region", { name: "Level" })).toBeNull()
    expect(screen.queryByRole("heading", { name: "Trophy case" })).toBeNull()
    expect(screen.queryByRole("heading", { name: "Your history" })).toBeNull()

    openTab("Trophies")
    expect(screen.getByRole("region", { name: "Level" })).toBeTruthy()
    expect(screen.getByRole("heading", { name: "Trophy case" })).toBeTruthy()
    const records = screen.getByRole("region", { name: "Records" })
    expect(within(records).getAllByRole("term").length).toBeGreaterThan(0)
    expect(screen.queryByRole("region", { name: "Your streak" })).toBeNull()
    expect(screen.queryByRole("heading", { name: "This week" })).toBeNull()

    openTab("History")
    expect(screen.getByRole("heading", { name: "Wall of Fame" })).toBeTruthy()
    const history = screen.getByRole("region", { name: "Your history" })
    expect(within(history).getByRole("list", { name: "Last 12 weeks" })).toBeTruthy()
    expect(within(history).queryAllByRole("term")).toHaveLength(0)
    expect(screen.queryByRole("region", { name: "Records" })).toBeNull()
  })

  it("a brand-new solo home's History says so in one quiet line", () => {
    const props = viewProps("solo")
    render(<ProgressScreenView {...props} me={{ ...props.me!, history: [] }} />)
    expect(screen.getByRole("heading", { name: "Better together" })).toBeTruthy()
    openTab("History")
    expect(
      within(screen.getByRole("tabpanel")).getByText(
        "Your weeks show up here once your first one closes.",
      ),
    ).toBeTruthy()
    expect(screen.queryByRole("heading", { name: "Your history" })).toBeNull()
    expect(screen.queryByRole("heading", { name: "Wall of Fame" })).toBeNull()
  })

  it("a solo home with closed weeks shows its history strip, without walls", () => {
    renderScenario("solo")
    openTab("History")
    expect(screen.getByRole("heading", { name: "Your history" })).toBeTruthy()
    expect(screen.queryByRole("heading", { name: "Wall of Fame" })).toBeNull()
  })

  it("shows loading and the error card whichever tab is picked", () => {
    const props = viewProps("five")
    const { rerender } = render(<ProgressScreenView {...props} state="loading" />)
    openTab("Trophies")
    expect(screen.getByRole("status", { name: "Loading progress" })).toBeTruthy()
    rerender(<ProgressScreenView {...props} state="error" />)
    expect(screen.getByRole("alert").textContent).toContain("We couldn’t load your progress.")
    openTab("History")
    expect(screen.getByRole("alert")).toBeTruthy()
  })

  it("keeps the focused tab focused when loading finishes", () => {
    const props = viewProps("five")
    const { rerender } = render(<ProgressScreenView {...props} state="loading" />)
    const trophies = screen.getByRole("tab", { name: "Trophies" })
    fireEvent.keyDown(screen.getByRole("tab", { name: "This week" }), { key: "ArrowRight" })
    expect(document.activeElement).toBe(trophies)
    rerender(<ProgressScreenView {...props} state="ready" />)
    expect(document.activeElement).toBe(trophies)
    expect(trophies.getAttribute("aria-selected")).toBe("true")
  })
})
