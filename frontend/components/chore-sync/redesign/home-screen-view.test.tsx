// @vitest-environment jsdom

import { readFileSync } from "node:fs"
import { cleanup, fireEvent, render, screen, within } from "@testing-library/react"
import { afterEach, describe, expect, it, vi } from "vitest"
import navigationStyles from "../bottom-nav.module.css"
import { HomeDesignPreview } from "./home-design-preview"
import { createHomePreviewViewModel } from "./home-preview-fixtures"

const homePreviewFixture = createHomePreviewViewModel("busy")
import styles from "./home-screen-view.module.css"
import sectionStyles from "./home-today-sections.module.css"
import { createProgressPreviewFixture } from "@/components/progress/progress-preview-fixtures"
import { StaticProgressProvider } from "@/lib/progress/progress-context"
import { ThanksProvider } from "@/lib/progress/thanks-context"
import { HouseTodaySection } from "./home-today-sections"
import {
  HomeScreenView,
  type HomeNavigationDestination,
  type HomeScreenViewModel,
  type HomeVisualTheme,
} from "./home-screen-view"

function renderHome({
  theme = "dark",
  viewModel = homePreviewFixture,
  onCompleteChore = vi.fn(),
  onRetry = vi.fn(),
  onOpenNotifications = vi.fn(),
  onNavigate = vi.fn(),
}: {
  theme?: HomeVisualTheme
  viewModel?: HomeScreenViewModel
  onCompleteChore?: (choreId: string) => void
  onRetry?: () => void
  onOpenNotifications?: () => void
  onNavigate?: (destination: HomeNavigationDestination) => void
} = {}) {
  return render(
    <HomeScreenView
      activeDestination="home"
      onCompleteChore={onCompleteChore}
      onNavigate={onNavigate}
      onOpenNotifications={onOpenNotifications}
      onRetry={onRetry}
      theme={theme}
      viewModel={viewModel}
    />,
  )
}

describe("HomeScreenView", () => {
  afterEach(cleanup)

  it.each(["loading", "error"] as const)(
    "says nothing about the week while it doesn't know: %s",
    (status) => {
      const onRetry = vi.fn()
      renderHome({ onRetry, viewModel: { ...homePreviewFixture, status } })
      expect(document.querySelector(`.${styles.personalStats}`)).toBeNull()
      expect(screen.queryByRole("region", { name: "Household weekly progress" })).toBeNull()
      if (status === "loading") {
        expect(screen.getByRole("status", { name: "Loading home overview" })).toBeTruthy()
      } else {
        expect(screen.getByRole("alert")).toBeTruthy()
        fireEvent.click(screen.getByRole("button", { name: "Try again" }))
        expect(onRetry).toHaveBeenCalledOnce()
      }
    },
  )

  it("shows the week's counts as plain numbers, without zero padding", () => {
    renderHome({
      viewModel: {
        ...homePreviewFixture,
        personalWeek: {
          ...homePreviewFixture.personalWeek,
          assignedCount: 3,
          completedCount: 0,
          dueTodayCount: 1,
          overdueCount: 12,
        },
      },
    })
    const stats = Array.from(document.querySelectorAll(`.${styles.personalStats} dd`)).map(
      (value) => value.textContent,
    )
    expect(stats).toEqual(["3", "0", "1", "12"])
  })

  it("keeps the top of Home and replaces the chore sections with Yours today, the house, jobs and Up next", () => {
    renderHome()

    expect(screen.getByRole("heading", { name: "Alex." })).toBeTruthy()
    expect(screen.getByText("The Common Room")).toBeTruthy()
    expect(screen.getByText("9 of 16 chores completed")).toBeTruthy()
    expect(screen.queryByRole("heading", { name: "Needs attention" })).toBeNull()
    expect(screen.queryByRole("heading", { name: "Today" })).toBeNull()

    const yours = screen.getByRole("region", { name: "Yours today" })
    expect(within(yours).getByText("4 LEFT")).toBeTruthy()
    expect(
      within(yours)
        .getAllByRole("heading", { level: 3 })
        .map((heading) => heading.textContent),
    ).toEqual([
      "Take out garbage",
      "Water the plants",
      "Clean shower tub",
      "Wipe kitchen counters",
      "Vacuum stairs",
    ])
    expect(within(yours).getByText("Maya asked 25 min ago")).toBeTruthy()
    expect(within(yours).getByText("Done 9:40 AM")).toBeTruthy()
    expect(within(yours).getAllByRole("button", { name: /^I did it/ })).toHaveLength(3)

    const house = screen.getByRole("region", { name: "The house today" })
    expect(within(house).getByText("2 OF 3 DONE")).toBeTruthy()
    expect(within(house).getByText("Overdue 2h")).toBeTruthy()
    expect(within(house).getByText("Matthew, Abubakar · reminded 1h")).toBeTruthy()

    // One collapsed row, no section heading of its own (Figma 539:1022).
    expect(screen.queryByRole("heading", { name: "Household jobs" })).toBeNull()
    const jobs = screen.getByRole("region", { name: "Household jobs" })
    expect(within(jobs).queryByText("2 WAITING")).toBeNull()
    expect(within(jobs).getByText("2 when needed · Bins to the curb (Kazi)")).toBeTruthy()
    // Straight under the house list.
    expect(house.nextElementSibling).toBe(jobs)

    const upNext = screen.getByRole("region", { name: "Up next" })
    expect(within(upNext).getByText("You")).toBeTruthy()
    expect(within(upNext).getByText("Sam")).toBeTruthy()
  })

  it("shows the done lines with Undo and the all-done line once everything is done", () => {
    const onUndoChore = vi.fn()
    render(
      <HomeScreenView
        activeDestination="home"
        onCompleteChore={vi.fn()}
        onNavigate={vi.fn()}
        onOpenNotifications={vi.fn()}
        onRetry={vi.fn()}
        onUndoChore={onUndoChore}
        theme="light"
        viewModel={createHomePreviewViewModel("all-done")}
      />,
    )
    const yours = screen.getByRole("region", { name: "Yours today" })
    expect(within(yours).getByText("ALL DONE")).toBeTruthy()
    expect(within(yours).getByText("All done for today. Nice work.")).toBeTruthy()
    expect(within(yours).queryByRole("button", { name: /^I did it/ })).toBeNull()
    fireEvent.click(within(yours).getByRole("button", { name: "Undo Take out trash" }))
    expect(onUndoChore).toHaveBeenCalledWith("trash", "card")
  })

  it("hides the house and every name for someone living alone", () => {
    // A job with nobody's turn yet still waits, so its row shows.
    renderHome({
      viewModel: {
        ...createHomePreviewViewModel("alone"),
        jobsSummary: homePreviewFixture.jobsSummary,
      },
    })
    expect(screen.queryByRole("region", { name: "The house today" })).toBeNull()
    // The jobs row moves up under Yours today.
    expect(screen.getByRole("region", { name: "Yours today" }).nextElementSibling).toBe(
      screen.getByRole("region", { name: "Household jobs" }),
    )
    const upNext = screen.getByRole("region", { name: "Up next" })
    expect(within(upNext).queryByText("You")).toBeNull()
  })

  it("says why a done line's Undo failed, under that line", () => {
    const viewModel = createHomePreviewViewModel("all-done")
    const message = "It's past midnight, so this can't be undone any more."
    const items = viewModel.yoursToday!.items.map((item) =>
      item.kind === "chore" && item.id === "trash"
        ? { ...item, card: { ...item.card, feedback: { tone: "error" as const, message } } }
        : item,
    )
    renderHome({ viewModel: { ...viewModel, yoursToday: { ...viewModel.yoursToday!, items } } })
    const yours = screen.getByRole("region", { name: "Yours today" })
    expect(within(yours).getByText(message)).toBeTruthy()
  })

  it("draws the Thank pill on a done house row in the screen's mint", () => {
    render(
      <StaticProgressProvider
        value={{
          me: createProgressPreviewFixture("five").me,
          viewerId: "alex",
          viewerName: "Alex",
          householdId: "household-1",
        }}
      >
        <ThanksProvider theme="dark">
          <div className={`${styles.screen} ${styles.darkTheme}`}>
            <HouseTodaySection house={homePreviewFixture.houseToday!} />
          </div>
        </ThanksProvider>
      </StaticProgressProvider>,
    )
    const house = screen.getByRole("region", { name: "The house today" })
    const pill = within(house).getByRole("button", { name: /^Thank / })
    expect(pill.parentElement?.className).toContain(sectionStyles.houseThanks)
    // Mint text and heart (#76e9de in dark, the light ink in light); only the title is muted.
    const sections = readFileSync(
      "components/chore-sync/redesign/home-today-sections.module.css",
      "utf8",
    )
    expect(sections).toMatch(
      /\.houseThanks \{[^}]*--pg-mint: var\(--thank-mint\);[^}]*--pg-mint-ink: var\(--thank-ink\);/,
    )
    const tokens = readFileSync(
      "components/chore-sync/redesign/chore-card-tokens.module.css",
      "utf8",
    )
    expect(tokens).toMatch(/\.dark \{[^}]*--thank-mint: #76e9de;[^}]*--thank-ink: #76e9de;/)
    expect(tokens).toMatch(/\.light \{[^}]*--thank-ink: #0d706c;/)
  })

  it("opens a housemate's chore, the jobs list and its rows in the sheet", () => {
    const onOpenHouseChore = vi.fn()
    render(
      <HomeScreenView
        activeDestination="home"
        onCompleteChore={vi.fn()}
        onNavigate={vi.fn()}
        onOpenHouseChore={onOpenHouseChore}
        onOpenNotifications={vi.fn()}
        onRetry={vi.fn()}
        theme="dark"
        viewModel={homePreviewFixture}
      />,
    )
    fireEvent.click(screen.getByRole("button", { name: /^Take out organic, Matthew/ }))
    expect(onOpenHouseChore).toHaveBeenLastCalledWith("organic", "card")
    const jobs = screen.getByRole("region", { name: "Household jobs" })
    fireEvent.click(within(jobs).getByRole("button", { name: /when needed · Bins/ }))
    expect(
      within(within(jobs).getByRole("list"))
        .getAllByRole("button")
        .map((row) => row.getAttribute("aria-label")?.split(",")[0]),
    ).toEqual(["Bins to the curb", "Recycling"]) // "Take out garbage" is in Yours today
    expect(
      screen.getByText("Tap a job to do it yourself or remind whoever's turn it is."),
    ).toBeTruthy()
    fireEvent.click(within(jobs).getByRole("button", { name: /^Bins to the curb, Kazi's turn/ }))
    expect(onOpenHouseChore).toHaveBeenLastCalledWith("bins", "job")
  })

  it("keeps the notification notice off the cards around it, in dark too", () => {
    const css = readFileSync("components/chore-sync/redesign/home-screen-view.module.css", "utf8")
    expect(css).toMatch(/\.pushNotice,\s*\.feedbackNotices \{[^}]*margin: 14px 16px;/)
  })

  it("offers Undo in the toast", () => {
    const onUndo = vi.fn()
    render(
      <HomeScreenView
        activeDestination="home"
        onCompleteChore={vi.fn()}
        onNavigate={vi.fn()}
        onOpenNotifications={vi.fn()}
        onRetry={vi.fn()}
        theme="dark"
        undoToast={{ id: "trash", message: "Marked done", onUndo, onDismiss: vi.fn() }}
        viewModel={homePreviewFixture}
      />,
    )
    const toast = screen.getByRole("status")
    expect(toast.textContent).toContain("Marked done")
    fireEvent.click(within(toast).getByRole("button", { name: "Undo" }))
    expect(onUndo).toHaveBeenCalledOnce()
  })

  it("switches the preview-local visual theme without relying on app theme state", () => {
    const { rerender, container } = renderHome()
    const rerenderTheme = (theme: HomeVisualTheme) =>
      rerender(
        <HomeScreenView
          activeDestination="home"
          onCompleteChore={vi.fn()}
          onNavigate={vi.fn()}
          onOpenNotifications={vi.fn()}
          onRetry={vi.fn()}
          theme={theme}
          viewModel={homePreviewFixture}
        />,
      )

    expect(container.firstElementChild?.getAttribute("data-preview-theme")).toBe("dark")
    rerenderTheme("light")
    expect(container.firstElementChild?.getAttribute("data-preview-theme")).toBe("light")
  })

  it("shows the unread count on an accent badge, not coral", () => {
    renderHome()
    const bell = screen.getByRole("button", { name: "Notifications, 3 unread" })
    const badge = bell.querySelector(`.${styles.notificationBadge}`)
    expect(badge?.textContent).toBe("3")
    // A CSS badge on the theme's accent; no coral artwork.
    expect(badge?.children).toHaveLength(0)
    const css = readFileSync("components/chore-sync/redesign/home-screen-view.module.css", "utf8")
    expect(css).toMatch(
      /\.notificationBadge \{[^}]*background: var\(--accent\);[^}]*color: var\(--screen-bg\);/,
    )
    expect(css).not.toMatch(/notification-badge\.svg/)
    // The accent each theme puts behind the count: mint in dark, teal in light.
    expect(css).toMatch(/^\.screen \{[^}]*--screen-bg: #061923;[^}]*--accent: #76e9de;/m)
    expect(css).toMatch(/^\.lightTheme \{[^}]*--screen-bg: #edf8f4;[^}]*--accent: #0d706c;/m)
  })

  it("caps the unread badge at 99+", () => {
    renderHome({
      viewModel: { ...homePreviewFixture, notificationCount: 120 },
    })
    expect(
      screen
        .getByRole("button", { name: "Notifications, 120 unread" })
        .querySelector(`.${styles.notificationBadge}`)?.textContent,
    ).toBe("99+")
  })

  it("renders the approved Figma asset layers in their component slots", () => {
    const { container } = renderHome({ theme: "light" })
    const assetSlots = [
      styles.backgroundAtmosphereCyan,
      styles.backgroundAtmosphereTwilight,
      styles.notificationGlass,
      styles.bellIcon,
      styles.avatarGlass,
      styles.avatarRim,
      styles.avatarArt,
      styles.householdGlyph,
      styles.householdAmbient,
      styles.orbitTrack,
      styles.orbitProgress,
      styles.orbitCenter,
      styles.orbitGlint,
      styles.timelineStop,
    ]

    for (const assetSlot of assetSlots) {
      expect(container.querySelector(`.${assetSlot}`)).not.toBeNull()
    }
    expect(container.querySelectorAll(`.${navigationStyles.icon}`)).toHaveLength(5)
  })

  it("keeps the % right after the number at 100% and marks three digits for the narrow layout", () => {
    for (const [completedCount, expected] of [
      [4, "100"],
      [3, "75"],
      [0, "0"],
    ] as const) {
      const { unmount } = renderHome({
        viewModel: {
          ...homePreviewFixture,
          householdWeek: { ...homePreviewFixture.householdWeek, completedCount, totalCount: 4 },
        },
      })
      const figure = screen.getByTestId("hero-figure")
      // The number and its % share one row, in that order, instead of a fixed % offset.
      expect(figure.className).toBe(styles.heroFigure)
      expect([...figure.children].map((child) => child.textContent)).toEqual([expected, "%"])
      expect(figure.children[1].className).toBe(styles.heroPercent)
      expect(figure.getAttribute("data-digits")).toBe(String(expected.length))
      unmount()
    }
  })

  it("renders loading and recoverable error states", () => {
    const loading = { ...homePreviewFixture, status: "loading" as const }
    const { rerender } = renderHome({ viewModel: loading })
    expect(screen.getByRole("status", { name: "Loading home overview" })).toBeTruthy()

    rerender(
      <HomeScreenView
        activeDestination="home"
        onCompleteChore={vi.fn()}
        onNavigate={vi.fn()}
        onOpenNotifications={vi.fn()}
        onRetry={vi.fn()}
        theme="dark"
        viewModel={{
          ...homePreviewFixture,
          status: "error",
          errorMessage: "Dashboard is unavailable.",
        }}
      />,
    )
    expect(screen.getByRole("alert").textContent).toBe("Dashboard is unavailable.")
  })

  it("says nobody else has chores when only the viewer has some today", () => {
    const quiet = createHomePreviewViewModel("no-chores")
    renderHome({ viewModel: { ...quiet, yoursToday: homePreviewFixture.yoursToday } })

    expect(screen.getByText("Nobody else has chores today.")).toBeTruthy()
    expect(screen.queryByText("The whole house gets a day off.")).toBeNull()
  })

  it("shows a calm line in each section on a quiet day (case 14)", () => {
    renderHome({ viewModel: createHomePreviewViewModel("no-chores") })

    expect(screen.getByText("0 LEFT")).toBeTruthy()
    expect(screen.getByText("No chores due today.")).toBeTruthy()
    expect(screen.getByText("Nobody has chores today.")).toBeTruthy()
    expect(screen.getByText("The whole house gets a day off.")).toBeTruthy()
    expect(screen.queryByRole("region", { name: "Household jobs" })).toBeNull()
  })

  it("wires completion, notification, retry, and navigation actions", () => {
    const onCompleteChore = vi.fn()
    const onRetry = vi.fn()
    const onOpenNotifications = vi.fn()
    const onNavigate = vi.fn()
    renderHome({ onCompleteChore, onRetry, onOpenNotifications, onNavigate })

    fireEvent.click(screen.getAllByRole("button", { name: /^I did it/ })[0])
    fireEvent.click(screen.getByRole("button", { name: "Notifications, 3 unread" }))
    fireEvent.click(screen.getByRole("button", { name: "Household" }))
    expect(onCompleteChore).toHaveBeenCalledWith("garbage", "job")
    expect(onOpenNotifications).toHaveBeenCalledOnce()
    expect(onNavigate).toHaveBeenCalledWith("household")

    cleanup()
    renderHome({
      onRetry,
      viewModel: { ...homePreviewFixture, status: "error", errorMessage: "Retry required." },
    })
    fireEvent.click(screen.getByRole("button", { name: "Try again" }))
    expect(onRetry).toHaveBeenCalledOnce()
  })

  it("wires push-health and independent retry actions", () => {
    const onRetry = vi.fn()
    const onRetryNotificationCount = vi.fn()
    const onPushAction = vi.fn()
    render(
      <HomeScreenView
        activeDestination="home"
        onCompleteChore={vi.fn()}
        onNavigate={vi.fn()}
        onOpenNotifications={vi.fn()}
        onPushAction={onPushAction}
        onRetry={onRetry}
        onRetryNotificationCount={onRetryNotificationCount}
        theme="dark"
        viewModel={{
          ...homePreviewFixture,
          pushNotice: {
            heading: "Notifications need attention",
            message: "Sync this browser to continue receiving reminders.",
            actionLabel: "Sync this browser",
          },
          refreshError: "Unable to refresh your dashboard.",
          notificationCountError: "Unable to refresh notifications.",
        }}
      />,
    )

    fireEvent.click(screen.getByRole("button", { name: "Sync this browser" }))
    const retryButtons = screen.getAllByRole("button", { name: "Try again" })
    fireEvent.click(retryButtons[0])
    fireEvent.click(retryButtons[1])

    expect(onPushAction).toHaveBeenCalledOnce()
    expect(onRetry).toHaveBeenCalledOnce()
    expect(onRetryNotificationCount).toHaveBeenCalledOnce()
  })

  it("renders a long light-mode push warning and keeps its action keyboard accessible", () => {
    const onPushAction = vi.fn()
    const message =
      "This browser no longer has a push subscription. Reconnect this browser to restore chore reminders and household updates."
    render(
      <HomeScreenView
        activeDestination="home"
        onCompleteChore={vi.fn()}
        onNavigate={vi.fn()}
        onOpenNotifications={vi.fn()}
        onPushAction={onPushAction}
        onRetry={vi.fn()}
        theme="light"
        viewModel={{
          ...homePreviewFixture,
          pushNotice: {
            heading: "Notifications need attention",
            message,
            actionLabel: "Restore notifications",
          },
        }}
      />,
    )

    expect(screen.getByRole("region", { name: "Push notification status" }).textContent).toContain(
      message,
    )
    const action = screen.getByRole("button", { name: "Restore notifications" })
    action.focus()
    expect(document.activeElement).toBe(action)
    fireEvent.click(action)
    expect(onPushAction).toHaveBeenCalledOnce()
  })

  it("switches between both modes with the preview controls", () => {
    render(<HomeDesignPreview />)

    expect(document.querySelector('[data-preview-theme="dark"]')).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Light" }))
    expect(document.querySelector('[data-preview-theme="light"]')).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Dark" }))
    expect(document.querySelector('[data-preview-theme="dark"]')).toBeTruthy()
  })

  it("keeps the scrollable main and fixed navigation in separate layers", () => {
    renderHome()

    const scrollContent = screen.getByRole("main")
    const navigation = screen.getByRole("navigation", { name: "Main" })

    expect(scrollContent.hasAttribute("data-scroll-container")).toBe(true)
    expect(scrollContent.nextElementSibling).toBe(navigation)
    expect(scrollContent.parentElement).toBe(navigation.parentElement)
  })
})
