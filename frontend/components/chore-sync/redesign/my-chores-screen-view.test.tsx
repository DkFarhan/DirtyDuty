// @vitest-environment jsdom

import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react"
import { afterEach, describe, expect, it, vi } from "vitest"
import navigationStyles from "../bottom-nav.module.css"
import styles from "./my-chores-screen-view.module.css"
import { MyChoresDesignPreview } from "./my-chores-design-preview"
import { createMyChoresScenario, myChoresPreviewFixture } from "./my-chores-preview-fixtures"
import { StaticProgressProvider } from "@/lib/progress/progress-context"
import type { AssignmentDTO } from "@/lib/household/chores"
import { createMyChoresApplicationViewModel } from "./my-chores-application-adapter"
import { housemateSheetView } from "./home-today"
import { HousemateChoreSheet } from "./housemate-chore-sheet"
import { StaticThanksProvider } from "@/lib/progress/thanks-context"
import {
  MyChoresScreenView,
  type MyChoresScreenViewProps,
  type MyChoresViewModel,
} from "./my-chores-screen-view"

function renderScreen({
  viewModel = myChoresPreviewFixture,
  ...overrides
}: Partial<Omit<MyChoresScreenViewProps, "viewModel">> & {
  viewModel?: MyChoresViewModel
} = {}) {
  const props: MyChoresScreenViewProps = {
    theme: "dark",
    tab: "upcoming",
    activeDestination: "my-chores",
    viewModel,
    onSelectTab: vi.fn(),
    onCompleteChore: vi.fn(),
    onRetry: vi.fn(),
    onNavigate: vi.fn(),
    ...overrides,
  }
  return render(<MyChoresScreenView {...props} />)
}

describe("MyChoresScreenView", () => {
  afterEach(() => {
    cleanup()
    vi.useRealTimers()
    window.history.replaceState({}, "", "/")
  })

  it("draws Upcoming with the Home chore card: jobs on your turn, attention, then later days", () => {
    const { container } = renderScreen()

    expect(screen.getByRole("heading", { name: "My chores." })).toBeTruthy()
    expect(screen.getByText("YOUR ROUTINE / THE COMMON ROOM")).toBeTruthy()
    expect(screen.getByText("1 YOUR TURN")).toBeTruthy()
    expect(screen.getByText("4 MORE ON YOUR LIST")).toBeTruthy()
    const card = (id: string) => container.querySelector(`[data-chore-id="${id}"]`) as HTMLElement
    expect(card("bathroom").getAttribute("data-yours-tone")).toBe("overdue")
    expect(card("bathroom").textContent).toContain("Bathroom · About 60 min · with Abubakar")
    expect(card("bathroom").textContent).toContain("2 of 6 steps")
    expect(card("kitchen-floor").getAttribute("data-yours-tone")).toBe("upcoming")
    expect(card("kitchen-floor").textContent).toContain("Sat, Dec 5 · 6:00 PM")
    expect(card("kitchen-floor").textContent).toContain("Kitchen · About 30 min · High priority")
    expect(card("vacuum").textContent).toContain("Sun, Dec 6 · 5:00 PM · moved from Sat")
    expect(card("vacuum").textContent).toContain("covering for Sam")
    expect(card("laundry").textContent).toContain("with Sam")
    for (const id of ["toilet-paper", "bathroom", "kitchen-floor", "vacuum", "laundry", "plants"])
      expect(within(card(id)).getByRole("button", { name: /I did it/ })).toBeTruthy()
    expect(screen.queryByRole("button", { name: /^Complete/ })).toBeNull()
  })

  it("says as many overdue as there are cards, and leaves Up next out when nothing else is left", () => {
    const [late] = myChoresPreviewFixture.attentionChores
    const attentionChores = Array.from({ length: 10 }, (_, index) => ({
      ...late,
      id: `late-${index}`,
    }))
    renderScreen({
      viewModel: {
        ...myChoresPreviewFixture,
        attentionChores,
        upcomingChores: [],
        householdJobs: [],
      },
    })
    const section = screen.getByRole("region", { name: /10\s+\/\s+NEEDS ATTENTION/ })
    expect(within(section).getByText("10 OVERDUE")).toBeTruthy()
    expect(within(section).getAllByRole("button", { name: /I did it/ })).toHaveLength(10)
    expect(screen.queryByRole("heading", { name: "Up next" })).toBeNull()
  })

  it("renders exact theme classes without reading app theme state", () => {
    const { container, rerender } = renderScreen({ theme: "light" })

    expect(container.firstElementChild?.getAttribute("data-preview-theme")).toBe("light")
    for (const selector of [styles.headerPlane, styles.headerBloom, styles.headerFade]) {
      expect(container.querySelector(`.${selector}`)).not.toBeNull()
    }
    expect(container.querySelectorAll(`.${navigationStyles.icon}`)).toHaveLength(5)

    rerender(
      <MyChoresScreenView
        activeDestination="my-chores"
        onCompleteChore={vi.fn()}
        onNavigate={vi.fn()}
        onRetry={vi.fn()}
        onSelectTab={vi.fn()}
        tab="upcoming"
        theme="dark"
        viewModel={myChoresPreviewFixture}
      />,
    )
    expect(container.firstElementChild?.getAttribute("data-preview-theme")).toBe("dark")
  })

  it("applies the selected tab styling consistently in both themes", () => {
    const { rerender } = renderScreen()

    for (const theme of ["dark", "light"] as const) {
      for (const tab of ["upcoming", "completed"] as const) {
        rerender(
          <MyChoresScreenView
            activeDestination="my-chores"
            onCompleteChore={vi.fn()}
            onNavigate={vi.fn()}
            onRetry={vi.fn()}
            onSelectTab={vi.fn()}
            tab={tab}
            theme={theme}
            viewModel={myChoresPreviewFixture}
          />,
        )

        for (const value of ["upcoming", "completed"] as const) {
          const element = screen.getByRole("tab", {
            name: value === "upcoming" ? "Upcoming" : "Completed",
          })
          expect(element.getAttribute("aria-selected")).toBe(String(tab === value))
          expect(element.classList.contains(styles.selectedTab)).toBe(tab === value)
        }
      }
    }
  })

  it("groups Completed by day in rows, with who did it and no completion controls", () => {
    const onSelectTab = vi.fn()
    const { container } = renderScreen({ onSelectTab, tab: "completed" })

    expect(
      screen.getAllByRole("heading", { level: 3 }).map((heading) => heading.textContent),
    ).toEqual(["Today", "Yesterday", "Tue, Dec 1"])
    const row = (id: string) => container.querySelector(`[data-chore-id="${id}"]`) as HTMLElement
    expect(row("organic").textContent).toContain("Done 10:57 AM · for Matthew")
    expect(row("microwave").textContent).toContain("Done 9:40 AM · Kitchen")
    expect(row("laundry-done").textContent).toContain("Sam did it for you · 8:10 PM")
    expect(row("shower").textContent).toContain("Kazi did it for you · 6:00 PM")
    expect(row("microwave").querySelector(`.${styles.category4}`)).not.toBeNull()
    expect(container.textContent).not.toMatch(/Completed by/)
    // No number here: the one in the header counts this week, and this list goes further back.
    expect(screen.getByRole("heading", { name: "Taken care of." })).toBeTruthy()
    expect(screen.getByText("Small wins add up.")).toBeTruthy()
    expect(screen.queryByRole("button", { name: /I did it/ })).toBeNull()

    fireEvent.click(screen.getByRole("tab", { name: "Upcoming" }))
    expect(onSelectTab).toHaveBeenCalledWith("upcoming")
  })

  it("shows Thank while the window is open and the thanks you received, with Progress on", () => {
    const { container } = render(
      <StaticProgressProvider
        value={{ status: "enabled", viewerId: "alex", viewerName: "Alex", householdId: "preview" }}
      >
        <StaticThanksProvider value={{ viewerId: "alex" }}>
          <MyChoresScreenView
            activeDestination="my-chores"
            onCompleteChore={vi.fn()}
            onNavigate={vi.fn()}
            onRetry={vi.fn()}
            onSelectTab={vi.fn()}
            tab="completed"
            theme="dark"
            viewModel={myChoresPreviewFixture}
          />
        </StaticThanksProvider>
      </StaticProgressProvider>,
    )
    const row = (id: string) => container.querySelector(`[data-chore-id="${id}"]`) as HTMLElement
    expect(within(row("laundry-done")).getByRole("button", { name: /Thank/ })).toBeTruthy()
    expect(row("organic").textContent).toContain("Abubakar thanked you")
    expect(within(row("shower")).queryByRole("button", { name: /Thank/ })).toBeNull()
  })

  it("keeps cancelled assignments visible without offering completion", () => {
    const [first] = myChoresPreviewFixture.upcomingChores
    const { container } = renderScreen({
      viewModel: {
        ...myChoresPreviewFixture,
        attentionChores: [],
        householdJobs: [],
        upcomingChores: [
          {
            ...first,
            title: "Cancelled chore",
            tone: "cancelled",
            statusText: "Cancelled · was Sat, Dec 5",
            card: { ...first.card, status: "CANCELLED", canComplete: false },
          },
        ],
      },
    })

    expect(container.querySelector(`#assignment-${first.id}`)).not.toBeNull()
    expect(screen.getByText("Cancelled chore")).toBeTruthy()
    expect(screen.getByText("Cancelled · was Sat, Dec 5")).toBeTruthy()
    expect(screen.queryByRole("button", { name: /I did it/ })).toBeNull()
  })

  it("counts Done from the open Progress week when the server sends it", () => {
    // The list holds chores done for the viewer too; the counter is what the viewer is credited
    // with this Progress week, the same number as Home and Progress.
    const { rerender } = renderScreen({
      viewModel: { ...myChoresPreviewFixture, weekDoneCount: 7 },
    })
    expect(screen.getByLabelText("Chore totals").textContent).toContain("7DONE")

    rerender(
      <MyChoresScreenView
        activeDestination="my-chores"
        onCompleteChore={vi.fn()}
        onNavigate={vi.fn()}
        onRetry={vi.fn()}
        onSelectTab={vi.fn()}
        tab="upcoming"
        theme="dark"
        viewModel={{ ...myChoresPreviewFixture, weekDoneCount: null }}
      />,
    )
    expect(screen.getByLabelText("Chore totals").textContent).toContain(
      `${myChoresPreviewFixture.completedChores.length}DONE`,
    )
  })

  it("shows Done as unavailable when its refresh failed", () => {
    renderScreen({
      viewModel: { ...myChoresPreviewFixture, weekDoneCount: 3, weekDoneUnavailable: true },
    })
    expect(screen.getByLabelText("Chore totals").textContent).toContain("—DONE")
  })

  it("renders empty Upcoming and Completed variants", () => {
    const { rerender } = renderScreen({
      viewModel: {
        ...myChoresPreviewFixture,
        attentionChores: [],
        upcomingChores: [],
        householdJobs: [],
      },
    })
    expect(screen.getByRole("heading", { name: "All caught up." })).toBeTruthy()
    expect(screen.getByText("No chores waiting. Enjoy the breathing room.")).toBeTruthy()
    expect(screen.getByText("0")).toBeTruthy()

    rerender(
      <MyChoresScreenView
        activeDestination="my-chores"
        onCompleteChore={vi.fn()}
        onNavigate={vi.fn()}
        onRetry={vi.fn()}
        onSelectTab={vi.fn()}
        tab="completed"
        theme="light"
        viewModel={{ ...myChoresPreviewFixture, completedChores: [], completedGroups: [] }}
      />,
    )
    expect(screen.getByRole("heading", { name: "A fresh start." })).toBeTruthy()
    expect(screen.getByText("Your completed chore history begins here.")).toBeTruthy()
  })

  it("renders loading, load-failed, and retained-data refresh-error states", () => {
    const onRetry = vi.fn()
    const { rerender, container } = renderScreen({
      viewModel: { ...myChoresPreviewFixture, status: "loading" },
      onRetry,
    })
    expect(screen.getByRole("status", { name: "Loading my chores" })).toBeTruthy()
    expect(screen.getByRole("main").getAttribute("aria-busy")).toBe("true")

    rerender(
      <MyChoresScreenView
        activeDestination="my-chores"
        onCompleteChore={vi.fn()}
        onNavigate={vi.fn()}
        onRetry={onRetry}
        onSelectTab={vi.fn()}
        tab="upcoming"
        theme="dark"
        viewModel={{
          ...myChoresPreviewFixture,
          status: "error",
          errorMessage: "Try again later.",
        }}
      />,
    )
    expect(screen.getByRole("alert").textContent).toBe("Try again later.")
    fireEvent.click(screen.getByRole("button", { name: "Try again" }))
    expect(onRetry).toHaveBeenCalledOnce()

    rerender(
      <MyChoresScreenView
        activeDestination="my-chores"
        onCompleteChore={vi.fn()}
        onNavigate={vi.fn()}
        onRetry={onRetry}
        onSelectTab={vi.fn()}
        tab="upcoming"
        theme="light"
        viewModel={{
          ...myChoresPreviewFixture,
          refreshError: "Refresh failed; showing saved chores.",
        }}
      />,
    )
    expect(screen.getByRole("alert").textContent).toBe("Refresh failed; showing saved chores.")
    expect(container.querySelector('[data-chore-id="kitchen-floor"]')).not.toBeNull()
    fireEvent.click(screen.getByRole("button", { name: "Retry" }))
    expect(onRetry).toHaveBeenCalledTimes(2)
  })

  it("wires chore completion, pending state, tab, retry, and navigation callbacks", () => {
    const onCompleteChore = vi.fn()
    const onSelectTab = vi.fn()
    const onNavigate = vi.fn()
    const { rerender } = renderScreen({ onCompleteChore, onSelectTab, onNavigate })

    const kitchenFloor = () =>
      document.querySelector('[data-chore-id="kitchen-floor"]') as HTMLElement
    fireEvent.click(within(kitchenFloor()).getByRole("button", { name: /I did it/ }))
    expect(onCompleteChore).toHaveBeenCalledWith("kitchen-floor", "card")
    fireEvent.click(screen.getByRole("tab", { name: "Completed" }))
    expect(onSelectTab).toHaveBeenCalledWith("completed")
    for (const [label, destination] of [
      ["Home", "home"],
      ["My Chores", "my-chores"],
      ["Household", "household"],
      ["Profile", "profile"],
    ] as const) {
      fireEvent.click(screen.getByRole("button", { name: label }))
      expect(onNavigate).toHaveBeenLastCalledWith(destination)
    }

    rerender(
      <MyChoresScreenView
        activeDestination="my-chores"
        onCompleteChore={onCompleteChore}
        onNavigate={onNavigate}
        onRetry={vi.fn()}
        onSelectTab={onSelectTab}
        tab="upcoming"
        theme="dark"
        viewModel={createMyChoresScenario("pending")}
      />,
    )
    const pendingButton = within(kitchenFloor()).getByRole("button", { name: /Completing/ })
    expect(pendingButton.hasAttribute("disabled")).toBe(true)
  })

  it("simulates a completion locally in the design preview", async () => {
    vi.useFakeTimers()
    render(<MyChoresDesignPreview />)

    expect(screen.getByText("Kitchen floor")).toBeTruthy()
    const kitchenFloor = () =>
      document.querySelector('[data-chore-id="kitchen-floor"]') as HTMLElement
    await act(async () => {
      fireEvent.click(within(kitchenFloor()).getByRole("button", { name: /I did it/ }))
    })
    const pending = within(kitchenFloor()).getByRole("button", { name: /Completing/ })
    expect(pending.hasAttribute("disabled")).toBe(true)
    await act(async () => {
      vi.advanceTimersByTime(850)
    })
    expect(screen.queryByText("Kitchen floor")).toBeNull()
  })

  it("keeps the fixed navigation outside the scroll container and marks My Chores active", () => {
    const { container } = renderScreen()
    const main = screen.getByRole("main")
    const navigation = screen.getByRole("navigation", { name: "Main" })

    expect(main.hasAttribute("data-scroll-container")).toBe(true)
    expect(main.nextElementSibling).toBe(navigation)
    expect(navigation.parentElement).toBe(container.firstElementChild)
    expect(screen.getByRole("button", { name: "My Chores" }).getAttribute("aria-current")).toBe(
      "page",
    )
    expect(styles.scrollContent).toBeTruthy()
  })

  it("switches the preview-local theme and hides controls in capture mode", () => {
    window.history.replaceState({}, "", "?theme=dark")
    render(<MyChoresDesignPreview />)

    expect(document.querySelector('[data-preview-theme="dark"]')).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Light" }))
    expect(document.querySelector('[data-preview-theme="light"]')).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Dark" }))
    expect(document.querySelector('[data-preview-theme="dark"]')).toBeTruthy()

    cleanup()
    window.history.replaceState({}, "", "?theme=light&capture=1")
    render(<MyChoresDesignPreview />)
    expect(document.querySelector('[data-preview-theme="light"]')).toBeTruthy()
    expect(screen.queryByLabelText("My Chores design preview controls")).toBeNull()
  })
})

describe("Needs doing instead of Overdue (F53)", () => {
  afterEach(cleanup)
  const NOW = new Date("2026-12-04T19:00:00Z").getTime()
  const ME = { userId: "user-1", displayName: "Alex" }
  const SAM = { userId: "user-2", displayName: "Sam" }
  const flagAt = "2026-12-04T18:30:00Z"
  function bins(deadlineFromFlag: boolean, turn = ME): AssignmentDTO {
    return {
      id: "bins",
      householdId: "household-1",
      choreId: "chore-bins",
      categoryName: "Household job",
      categoryIcon: null,
      title: "Bins",
      scheduledFor: "2026-12-04",
      dueAt: deadlineFromFlag ? "2026-12-05T06:30:00Z" : "2026-12-04T17:00:00Z",
      status: "PENDING",
      priority: "NORMAL",
      difficulty: 1,
      estimatedMinutes: null,
      assignees: [turn],
      canComplete: true,
      completedAt: null,
      completedByDisplayName: null,
      overdue: !deadlineFromFlag,
      deadlineFromFlag,
      kind: "AS_NEEDED",
      turn,
      flag: { at: flagAt, byUserId: ME.userId, byDisplayName: ME.displayName },
    }
  }
  const myChores = (job: AssignmentDTO) =>
    createMyChoresApplicationViewModel({
      upcoming: [job],
      completed: [],
      currentUserId: ME.userId,
      currentUserName: ME.displayName,
      householdName: "The Common Room",
      householdTimezone: "UTC",
      householdId: "household-1",
      completingIds: new Set(),
      now: NOW,
      status: "loaded",
      errorMessage: null,
      refreshError: null,
      actionError: null,
    })

  it("draws the My Chores job card amber with Needs doing, or Overdue when really late", () => {
    const { container, unmount } = renderScreen({ viewModel: myChores(bins(true)) })
    const card = () => container.querySelector('[data-chore-id="bins"]') as HTMLElement
    expect(card().getAttribute("data-yours-tone")).toBe("needs")
    expect(card().textContent).toContain("Needs doing by 6:30 AM tomorrowYou asked 30 min ago")
    expect(card().textContent).not.toContain("Overdue")
    unmount()

    const late = renderScreen({ viewModel: myChores(bins(false)) })
    const lateCard = late.container.querySelector('[data-chore-id="bins"]') as HTMLElement
    expect(lateCard.getAttribute("data-yours-tone")).toBe("overdue")
    expect(lateCard.textContent).toContain("Overdue")
  })

  it("draws the housemate sheet's status amber with Needs doing, or Overdue", () => {
    const sheet = (fromFlag: boolean) =>
      render(
        <HousemateChoreSheet
          inline
          onClose={vi.fn()}
          onComplete={vi.fn()}
          onOpenHistory={vi.fn()}
          onRemind={vi.fn()}
          theme="light"
          view={housemateSheetView(bins(fromFlag, SAM), ME.userId, "UTC", NOW, (a) => a.title)}
        />,
      )
    const needs = sheet(true)
    const status = needs.container.querySelector("[data-sheet-tone]") as HTMLElement
    expect(status.getAttribute("data-sheet-tone")).toBe("needs")
    expect(status.textContent).toBe("Needs doing by 6:30 AM tomorrow")
    expect(needs.container.textContent).toContain("You asked 30 min ago")
    needs.unmount()

    const late = sheet(false).container.querySelector("[data-sheet-tone]") as HTMLElement
    expect(late.getAttribute("data-sheet-tone")).toBe("overdue")
    expect(late.textContent).toMatch(/^Overdue · was due/)
  })
})
