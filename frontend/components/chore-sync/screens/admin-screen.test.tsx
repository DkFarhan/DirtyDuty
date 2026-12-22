// @vitest-environment jsdom

import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"

const mocks = vi.hoisted(() => ({
  activeHousehold: {
    id: "home-a",
    name: "Home A",
    timezone: "UTC",
    currentUserRole: "OWNER",
    createdAt: "2026-10-01T00:00:00Z",
  },
  list: vi.fn(),
  options: vi.fn(),
  navigate: vi.fn(),
  editChore: vi.fn(),
  pause: vi.fn(),
  activate: vi.fn(),
  archive: vi.fn(),
}))

vi.mock("@/lib/chore-sync/store", () => ({
  useChoreSync: () => ({ navigate: mocks.navigate, editChore: mocks.editChore }),
}))

vi.mock("@/lib/household/household-context", () => ({
  useHouseholds: () => ({ activeHousehold: mocks.activeHousehold }),
}))

vi.mock("@/lib/household/chores", () => ({
  categoryIcon: () => "🧹",
  DEFAULT_CATEGORY_ICON: "general",
  choreApi: {
    list: mocks.list,
    options: mocks.options,
    pause: mocks.pause,
    activate: mocks.activate,
    archive: mocks.archive,
  },
}))

vi.mock("@/lib/data-sync/data-sync-context", () => ({
  householdChoreResource: (id: string) => `${id}:chores`,
  useDataSync: () => ({ revision: 0, invalidate: vi.fn() }),
}))

import { AdminScreen } from "./admin-screen"
import designStyles from "../redesign/household-secondary-design-preview.module.css"

const choreA = {
  id: "chore-a",
  householdId: "home-a",
  categoryId: null,
  title: "Home A chore",
  description: null,
  defaultPriority: "NORMAL" as const,
  difficulty: 1,
  estimatedMinutes: null,
  requiresVerification: false,
  active: true,
  archivedAt: null,
  createdAt: "2026-10-01T00:00:00Z",
  updatedAt: "2026-10-01T00:00:00Z",
  schedule: null,
}

const choreB = {
  ...choreA,
  id: "chore-b",
  householdId: "home-b",
  title: "Home B chore",
}

const choreC = {
  ...choreA,
  id: "chore-c",
  title: "Home C chore",
}

describe("admin screen household isolation", () => {
  beforeEach(() => {
    mocks.activeHousehold = {
      id: "home-a",
      name: "Home A",
      timezone: "UTC",
      currentUserRole: "OWNER",
      createdAt: "2026-10-01T00:00:00Z",
    }
    mocks.list
      .mockReset()
      .mockImplementation(async (id: string) => (id === "home-a" ? [choreA] : [choreB]))
    mocks.options.mockReset().mockResolvedValue({
      categories: [],
      activeMembers: [
        { userId: "member-1", displayName: "Farhan" },
        { userId: "member-2", displayName: "Aisha" },
        { userId: "member-3", displayName: "Salman" },
      ],
    })
    mocks.navigate.mockReset()
    mocks.editChore.mockReset()
    mocks.pause.mockReset()
    mocks.activate.mockReset()
    mocks.archive.mockReset()
  })

  afterEach(() => cleanup())

  it("omits primary navigation and returns to Household from its back button", async () => {
    render(<AdminScreen />)

    await screen.findByText("Home A chore")
    expect(screen.queryByRole("navigation", { name: "Primary navigation" })).toBeNull()

    fireEvent.click(screen.getByRole("button", { name: "Back" }))
    expect(mocks.navigate).toHaveBeenCalledWith("household")
  })

  it("hides the previous household chores while loading another household and retains retry behavior", async () => {
    const view = render(<AdminScreen />)
    expect(await screen.findByText("Home A chore")).toBeTruthy()

    mocks.activeHousehold = { ...mocks.activeHousehold, id: "home-b", name: "Home B" }
    mocks.list
      .mockRejectedValueOnce(new Error("Temporary chore outage."))
      .mockResolvedValueOnce([choreB])
    view.rerender(<AdminScreen />)

    await screen.findByRole("alert")
    expect(screen.queryByText("Home A chore")).toBeNull()
    expect(screen.getByRole("button", { name: "Try again" })).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Try again" }))

    expect(await screen.findByText("Home B chore")).toBeTruthy()
    expect(screen.queryByText("Home A chore")).toBeNull()
    await waitFor(() => expect(mocks.list).toHaveBeenCalledWith("home-b"))
  })

  it("shows live chore/member statistics and routes the header action to chore creation", async () => {
    const activeRoutine = {
      ...choreA,
      categoryId: "laundry",
      title: "Laundry",
      difficulty: 3,
      estimatedMinutes: 20,
      schedule: {
        recurrenceRule: "FREQ=DAILY",
        timezone: "UTC",
        startsOn: "2026-10-01",
        endsOn: null,
        dueTime: "12:30",
        assignmentStrategy: "FIXED" as const,
        peopleNeeded: 1,
        fixedAssigneeUserId: "member-2",
        participantUserIds: ["member-2"],
        active: true,
      },
    }
    const pausedRoutine = {
      ...choreA,
      id: "paused",
      title: "Paused routine",
      active: false,
    }
    const archivedRoutine = {
      ...choreA,
      id: "archived",
      title: "Archived routine",
      active: false,
      archivedAt: "2026-10-15T00:00:00Z",
    }
    mocks.list.mockResolvedValueOnce([activeRoutine, pausedRoutine, archivedRoutine])
    mocks.options.mockResolvedValueOnce({
      categories: [
        {
          id: "laundry",
          name: "Laundry",
          iconKey: "🧺",
          sortOrder: 1,
          createdAt: "2026-10-01T00:00:00Z",
        },
      ],
      activeMembers: [
        { userId: "member-1", displayName: "Farhan" },
        { userId: "member-2", displayName: "Aisha" },
        { userId: "member-3", displayName: "Salman" },
      ],
    })

    const { container } = render(<AdminScreen />)

    expect(await screen.findByRole("heading", { name: "Laundry" })).toBeTruthy()
    expect(screen.queryByText("Archived routine")).toBeNull()
    expect(screen.getByText("Scheduled now").previousElementSibling?.textContent).toBe("1")
    // Paused shows because one chore is paused (no "Paused 0 · Ready when you are" filler).
    expect(screen.getByText("Paused chores").previousElementSibling?.textContent).toBe("1")
    expect(screen.getByText("People in the rotation").previousElementSibling?.textContent).toBe("3")
    expect(screen.getByText("2 chores")).toBeTruthy()
    const choreMetadata = Array.from(container.querySelectorAll("p")).map((paragraph) =>
      paragraph.textContent?.replace(/\s+/g, " ").trim(),
    )
    expect(choreMetadata).toContain("Laundry · Daily · 12:30 PM")
    expect(choreMetadata).toContain("Specific people · Aisha · Effort 3/5 · ~20 min")
    expect(container.textContent).not.toContain("No schedule")
    const laundryCard = screen.getByRole("heading", { name: "Laundry" }).closest("article")
    expect(laundryCard?.querySelector(":scope > .contents")).toBeTruthy()
    expect(laundryCard?.querySelector("[class*=choreIcon]")?.className).not.toContain("bg-teal-50")
    expect(laundryCard?.querySelector("[class*=activePill]")?.className).not.toContain(
      "bg-emerald-50",
    )
    expect(laundryCard?.querySelector("[class*=moreButton]")?.className).not.toContain(
      "text-slate-500",
    )
    expect(laundryCard?.querySelector("p[class*=metaLine] span")?.textContent).toBe("·")
    const pausedCard = screen.getByRole("heading", { name: "Paused routine" }).closest("article")
    expect(pausedCard?.querySelector("[class*=pausedPill]")).toBeTruthy()
    expect(pausedCard?.querySelector("[class*=pausedPill]")?.className).not.toContain(
      "bg-slate-100",
    )
    expect(screen.getAllByRole("button", { name: "Create a chore" })).toHaveLength(1)

    fireEvent.click(screen.getByRole("button", { name: "Create a chore" }))
    expect(mocks.navigate).toHaveBeenCalledWith("create-chore")
  })

  it("preserves chore menu edit and pause actions", async () => {
    const pausedRoutine = { ...choreA, active: false }
    mocks.list.mockResolvedValueOnce([choreA])
    mocks.pause.mockResolvedValueOnce(pausedRoutine)

    render(<AdminScreen />)
    await screen.findByRole("heading", { name: "Home A chore" })

    fireEvent.click(screen.getByRole("button", { name: "Actions for Home A chore" }))
    fireEvent.click(screen.getByRole("button", { name: "Edit" }))
    expect(mocks.editChore).toHaveBeenCalledWith("chore-a")

    fireEvent.click(screen.getByRole("button", { name: "Actions for Home A chore" }))
    fireEvent.click(screen.getByRole("button", { name: "Actions for Home A chore" }))
    fireEvent.click(screen.getByRole("button", { name: "Pause" }))
    await waitFor(() => expect(mocks.pause).toHaveBeenCalledWith("home-a", "chore-a"))
  })

  it("shows an amber Needs someone chip with a Choose who action for a chore nobody is left to do", async () => {
    const orphaned = {
      ...choreA,
      title: "Take out the bins",
      schedule: {
        recurrenceRule: "FREQ=WEEKLY;BYDAY=MO",
        timezone: "UTC",
        startsOn: "2026-10-05",
        endsOn: null,
        dueTime: null,
        assignmentStrategy: "FIXED" as const,
        peopleNeeded: 1,
        fixedAssigneeUserId: null,
        participantUserIds: [],
        active: false,
        needsSomeone: true,
      },
    }
    mocks.list.mockResolvedValueOnce([orphaned])

    render(<AdminScreen />)
    const card = (await screen.findByRole("heading", { name: "Take out the bins" })).closest(
      "article",
    ) as HTMLElement
    const chip = within(card).getByText("Needs someone")
    expect(chip.className).toContain(designStyles.needsSomeonePill)
    expect(within(card).queryByText("Active")).toBeNull()
    expect(within(card).queryByText(/Fixed assignment/)).toBeNull()
    // The summary doesn't count it as Active either: nobody is left to do it.
    const activeSummary = screen.getByText("Active", { selector: "span" }).closest("article")
    expect(orphaned.active).toBe(true)
    expect(activeSummary?.querySelector("strong")?.textContent).toBe("0")

    fireEvent.click(within(card).getByRole("button", { name: "Choose who" }))
    expect(mocks.editChore).toHaveBeenCalledWith(orphaned.id, "who")
  })

  it("contains focus in the archive dialog and restores its action trigger", async () => {
    render(<AdminScreen />)
    await screen.findByRole("heading", { name: "Home A chore" })

    const trigger = screen.getByRole("button", { name: "Actions for Home A chore" })
    fireEvent.click(trigger)
    fireEvent.click(screen.getByRole("button", { name: "Archive" }))

    const dialog = screen.getByRole("dialog", { name: "Archive chore?" })
    const cancelButton = within(dialog).getByRole("button", { name: "Cancel" })
    const archiveButton = within(dialog).getByRole("button", { name: "Archive" })
    await waitFor(() => expect(document.activeElement).toBe(cancelButton))
    fireEvent.keyDown(document, { key: "Tab", shiftKey: true })
    expect(document.activeElement).toBe(archiveButton)
    fireEvent.keyDown(document, { key: "Escape" })

    expect(screen.queryByRole("dialog")).toBeNull()
    await waitFor(() => expect(document.activeElement).toBe(trigger))
  })

  it("raises only the card whose action menu is open", async () => {
    mocks.list.mockResolvedValueOnce([
      choreA,
      { ...choreA, id: "chore-b", title: "Middle chore" },
      choreC,
    ])

    render(<AdminScreen />)
    await screen.findByRole("heading", { name: "Home A chore" })

    const firstCard = screen.getByRole("heading", { name: "Home A chore" }).closest("article")
    const middleCard = screen.getByRole("heading", { name: "Middle chore" }).closest("article")
    const lastCard = screen.getByRole("heading", { name: "Home C chore" }).closest("article")
    const firstMenuButton = screen.getByRole("button", { name: "Actions for Home A chore" })
    const lastMenuButton = screen.getByRole("button", { name: "Actions for Home C chore" })

    fireEvent.click(firstMenuButton)
    expect(firstCard?.classList.contains(designStyles.choreCardMenuOpen)).toBe(true)
    expect(middleCard?.classList.contains(designStyles.choreCardMenuOpen)).toBe(false)
    expect(lastCard?.classList.contains(designStyles.choreCardMenuOpen)).toBe(false)
    expect(screen.getAllByRole("button", { name: /^(Edit|Pause|Archive)$/ })).toHaveLength(3)

    fireEvent.click(lastMenuButton)
    expect(firstCard?.classList.contains(designStyles.choreCardMenuOpen)).toBe(false)
    expect(middleCard?.classList.contains(designStyles.choreCardMenuOpen)).toBe(false)
    expect(lastCard?.classList.contains(designStyles.choreCardMenuOpen)).toBe(true)
    expect(firstMenuButton.getAttribute("aria-expanded")).toBe("false")
    expect(lastMenuButton.getAttribute("aria-expanded")).toBe("true")
    expect(screen.getAllByRole("button", { name: /^(Edit|Pause|Archive)$/ })).toHaveLength(3)
  })
})
