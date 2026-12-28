// @vitest-environment jsdom

import { cleanup, fireEvent, render, screen, within } from "@testing-library/react"
import { afterEach, describe, expect, it, vi } from "vitest"
import { HomeScreenView } from "./redesign/home-screen-view"
import { createHomePreviewViewModel } from "./redesign/home-preview-fixtures"
import { MyChoresScreenView } from "./redesign/my-chores-screen-view"
import { createMyChoresScenario } from "./redesign/my-chores-preview-fixtures"

const owner = { canManage: true, adding: false, error: null }
const member = { canManage: false, adding: false, error: null }

function renderHome(basics: typeof owner, scenario: "first" | "busy" = "first", handlers = {}) {
  return render(
    <HomeScreenView
      activeDestination="home"
      onCompleteChore={vi.fn()}
      onNavigate={vi.fn()}
      onOpenNotifications={vi.fn()}
      onRetry={vi.fn()}
      theme="dark"
      viewModel={createHomePreviewViewModel(scenario, basics)}
      {...handlers}
    />,
  )
}

describe("Start with the basics", () => {
  afterEach(cleanup)

  it("welcomes a brand-new home on Home with one Add a chore button (case 06)", () => {
    const onAddChore = vi.fn()
    renderHome(owner, "first", { onAddChore })
    const yours = screen.getByRole("region", { name: "Yours today" })
    expect(within(yours).getByRole("heading", { name: "Let's add your first chore" })).toBeTruthy()
    expect(screen.queryByLabelText("Household weekly progress")).toBeNull()
    expect(screen.queryByRole("heading", { name: "The house today" })).toBeNull()
    expect(screen.queryByRole("heading", { name: "Up next" })).toBeNull()
    fireEvent.click(within(yours).getByRole("button", { name: "Add a chore" }))
    expect(onAddChore).toHaveBeenCalledOnce()
  })

  it("tells people who can't add chores that their housemates can", () => {
    renderHome(member)
    expect(screen.getByRole("heading", { name: "No chores here yet." })).toBeTruthy()
    expect(screen.getByText("Your housemates can add the first one.")).toBeTruthy()
    expect(screen.queryByText(/add your first chore/)).toBeNull()
    expect(screen.queryByRole("button", { name: "Add a chore" })).toBeNull()
  })

  it("is gone once the household has a chore", () => {
    renderHome(owner, "busy")
    expect(screen.queryByRole("heading", { name: "Let's add your first chore" })).toBeNull()
    expect(screen.getByRole("heading", { name: "Up next" })).toBeTruthy()
  })

  it("replaces My Chores' empty states", () => {
    const empty = createMyChoresScenario("empty-upcoming")
    const view = (basics: typeof owner | null, tab: "upcoming" | "completed") => (
      <MyChoresScreenView
        activeDestination="my-chores"
        onCompleteChore={vi.fn()}
        onNavigate={vi.fn()}
        onRetry={vi.fn()}
        onSelectTab={vi.fn()}
        tab={tab}
        theme="light"
        viewModel={{ ...empty, completedChores: [], basics }}
      />
    )
    const { rerender } = render(view(member, "upcoming"))
    expect(screen.getByTestId("start-with-basics")).toBeTruthy()
    rerender(view(member, "completed"))
    expect(screen.getByTestId("start-with-basics")).toBeTruthy()
    rerender(view(null, "upcoming"))
    expect(screen.queryByTestId("start-with-basics")).toBeNull()
  })
})
