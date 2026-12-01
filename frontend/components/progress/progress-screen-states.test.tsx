// @vitest-environment jsdom

import { cleanup, render, screen } from "@testing-library/react"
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
    expect(screen.getByText("Your first medal is close")).toBeTruthy()
    expect(screen.getByText("Your history starts this week")).toBeTruthy()
    expect(screen.queryByRole("heading", { name: "Better together" })).toBeNull()
  })

  it("a shared home keeps its ranking and walls", () => {
    renderScenario("five")
    expect(screen.getByRole("heading", { name: "This week" })).toBeTruthy()
    expect(screen.getByRole("heading", { name: "Wall of Fame" })).toBeTruthy()
    expect(screen.queryByRole("heading", { name: "Better together" })).toBeNull()
  })
})
