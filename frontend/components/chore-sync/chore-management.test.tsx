// @vitest-environment jsdom

import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import "@/test/every-screen"
import { AppShell } from "./app-shell"
import { clearCsrfToken } from "@/lib/auth/api"
import { stubAuthFeatures } from "../../test/stub-auth-features"

vi.mock("@/lib/board/api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@/lib/board/api")>()
  // The Board loads on its own requests; these tests script the chore and household ones.
  return {
    ...actual,
    boardApi: {
      ...actual.boardApi,
      board: () =>
        Promise.resolve({
          posts: [],
          pastCount: 0,
          unseenCount: 0,
          viewerIsAdmin: false,
          members: [],
        }),
      unseen: () => Promise.resolve({ unseenCount: 0 }),
    },
  }
})

vi.mock("@/lib/notifications/api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@/lib/notifications/api")>()
  return {
    ...actual,
    notificationApi: {
      ...actual.notificationApi,
      preferences: () =>
        Promise.resolve({
          choreAssignedEnabled: true,
          choreRemindersEnabled: true,
          overdueEnabled: true,
          choreCompletionEnabled: true,
          householdUpdatesEnabled: true,
          quietHoursStart: null,
          quietHoursEnd: null,
          notificationStyleOverride: null,
          householdNotificationStyle: "NORMAL",
          funnyNotificationsEnabled: false,
          competitiveNotificationsEnabled: true,
          pushEnabled: false,
        }),
    },
  }
})

const fetchMock = vi.fn<typeof fetch>()
const user = {
  userId: "user-1",
  displayName: "Jahid",
  email: "jahid@example.com",
  emailVerified: true,
  hasPassword: true,
  authProviders: ["PASSWORD"],
}
const household = {
  id: "home-1",
  name: "Apartment 305",
  timezone: "America/Sao_Paulo",
  currentUserRole: "OWNER",
  createdAt: "2026-09-25T12:00:00Z",
}
const dashboard = {
  weekSummary: { completedCount: 0, totalCount: 0, completionPercentage: 0 },
  today: [],
  thisWeek: [],
}
const options = {
  categories: [
    {
      id: "category-1",
      name: "Kitchen",
      iconKey: "🧹",
      sortOrder: 0,
      createdAt: "2026-09-25T12:00:00Z",
    },
  ],
  activeMembers: [
    { userId: "user-1", displayName: "Jahid" },
    { userId: "user-2", displayName: "Ahmed" },
  ],
}
const savedChore = {
  id: "chore-1",
  householdId: household.id,
  categoryId: "category-1",
  title: "Clean Kitchen",
  description: "Wipe counters",
  defaultPriority: "NORMAL",
  difficulty: 3,
  estimatedMinutes: 20,
  requiresVerification: false,
  active: true,
  archivedAt: null,
  createdAt: "2026-09-25T12:00:00Z",
  updatedAt: "2026-09-25T12:00:00Z",
  schedule: {
    recurrenceRule: "FREQ=WEEKLY;BYDAY=MO",
    timezone: "America/Sao_Paulo",
    startsOn: "2026-09-28",
    endsOn: null,
    dueTime: "18:00:00",
    assignmentStrategy: "FIXED",
    peopleNeeded: 1,
    fixedAssigneeUserId: "user-1",
    participantUserIds: [],
    active: true,
  },
}

function jsonResponse(payload: unknown, status = 200) {
  return new Response(JSON.stringify(payload), {
    status,
    headers: { "content-type": "application/json" },
  })
}

async function openHousehold() {
  fetchMock
    .mockResolvedValueOnce(jsonResponse(user))
    .mockResolvedValueOnce(jsonResponse([household]))
    .mockResolvedValueOnce(jsonResponse(dashboard))
  render(<AppShell />)
  await screen.findByRole("heading", { name: "Yours today" }, { timeout: 3_000 })
  fireEvent.click(screen.getByRole("button", { name: "Household" }))
}

async function enterChores() {
  fireEvent.click(screen.getByRole("button", { name: /Manage chores/ }))
  await screen.findByRole("heading", { name: "Manage chores" })
}

describe("chore management", () => {
  beforeEach(() => {
    fetchMock.mockReset()
    stubAuthFeatures(fetchMock)
    clearCsrfToken()
    localStorage.clear()
    sessionStorage.clear()
  })

  afterEach(() => {
    cleanup()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
    clearCsrfToken()
  })

  it("distinguishes loading from empty chore state", async () => {
    let resolveList!: (response: Response) => void
    await openHousehold()
    fetchMock
      .mockReturnValueOnce(
        new Promise((resolve) => {
          resolveList = resolve
        }),
      )
      .mockResolvedValueOnce(jsonResponse(options))
    await enterChores()
    expect(screen.getByLabelText("Loading chores")).toBeTruthy()
    resolveList(jsonResponse([]))
    expect(await screen.findByText("No shared chores yet.")).toBeTruthy()
    expect(screen.getByText("Create your first chore and keep the household moving.")).toBeTruthy()
  })

  it("shows a recoverable error instead of treating a failed request as empty", async () => {
    await openHousehold()
    fetchMock
      .mockRejectedValueOnce(new TypeError("offline"))
      .mockResolvedValueOnce(jsonResponse(options))
    await enterChores()
    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      "Unable to connect to DirtyDuty. Please try again.",
    )
    expect(screen.queryByText("No shared chores yet.")).toBeNull()
  })

  it.each([
    [200, "below"],
    // Five items: it would fit, but only just.
    [236, "above"],
    [300, "above"],
  ])("opens a %ipx tall menu %s its button when 250px are left", async (height, side) => {
    await openHousehold()
    fetchMock
      .mockResolvedValueOnce(jsonResponse([savedChore]))
      .mockResolvedValueOnce(jsonResponse(options))
    await enterChores()
    const button = await screen.findByRole("button", { name: "Actions for Clean Kitchen" })
    const bottom = window.innerHeight - 250
    vi.spyOn(button, "getBoundingClientRect").mockReturnValue(new DOMRect(0, bottom - 32, 32, 32))
    const offsetHeight = vi
      .spyOn(HTMLElement.prototype, "offsetHeight", "get")
      .mockReturnValue(height)

    fireEvent.click(button)

    const menu = screen.getByRole("button", { name: "Duplicate chore" }).parentElement!
    expect(menu.className.includes("actionMenuAbove")).toBe(side === "above")
    offsetHeight.mockRestore()
  })

  it("renders backend chore definitions and persists pause lifecycle actions", async () => {
    await openHousehold()
    fetchMock
      .mockResolvedValueOnce(jsonResponse([savedChore]))
      .mockResolvedValueOnce(jsonResponse(options))
    await enterChores()

    expect(await screen.findByRole("heading", { name: "Clean Kitchen" })).toBeTruthy()
    const choreCard = screen.getByRole("heading", { name: "Clean Kitchen" }).closest("article")
    expect(choreCard?.textContent).toContain("Weekly on Mon · 6:00 PM")
    expect(screen.getByText("Specific people · Jahid · Effort 3/5 · ~20 min")).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Actions for Clean Kitchen" }))
    fetchMock
      .mockResolvedValueOnce(jsonResponse({ token: "lifecycle-csrf", headerName: "X-CSRF-TOKEN" }))
      .mockResolvedValueOnce(jsonResponse({ ...savedChore, active: false }))
      .mockResolvedValueOnce(
        jsonResponse([
          { ...savedChore, active: false, schedule: { ...savedChore.schedule, active: false } },
        ]),
      )
      .mockResolvedValueOnce(jsonResponse(options))
    fireEvent.click(screen.getByRole("button", { name: "Pause" }))

    await waitFor(() =>
      expect(
        fetchMock.mock.calls.some(
          ([url, request]) =>
            url === "http://localhost:8080/api/households/home-1/chores/chore-1/pause" &&
            request?.method === "POST",
        ),
      ).toBe(true),
    )
    expect(await within(choreCard!).findByText("Paused")).toBeTruthy()
  })

  it("creates a real weekly chore using the household timezone and selected category", async () => {
    await openHousehold()
    fetchMock
      .mockResolvedValueOnce(jsonResponse([]))
      .mockResolvedValueOnce(jsonResponse(options))
      .mockResolvedValueOnce(jsonResponse(options))
      .mockResolvedValueOnce(jsonResponse({ token: "chore-csrf", headerName: "X-CSRF-TOKEN" }))
      .mockResolvedValueOnce(jsonResponse({ id: "chore-1" }, 201))
      .mockResolvedValueOnce(jsonResponse([]))
      .mockResolvedValueOnce(jsonResponse(options))
    await enterChores()
    await screen.findByText("No shared chores yet.")

    fireEvent.click(screen.getAllByRole("button", { name: "Create chore" })[0])
    await screen.findByRole("heading", { name: "Create a chore" })
    fireEvent.change(await screen.findByLabelText("What needs doing?"), {
      target: { value: "  Clean Kitchen  " },
    })
    // The name already guessed Kitchen; picking it keeps it whatever the name says.
    fireEvent.click(screen.getByRole("button", { name: /^Category/ }))
    fireEvent.click(
      within(screen.getByRole("dialog", { name: "Category" })).getByRole("button", {
        name: /Kitchen/,
      }),
    )
    fireEvent.click(screen.getByRole("button", { name: "Create chore" }))

    await screen.findByRole("heading", { name: "Manage chores" })
    const createRequest = fetchMock.mock.calls.find(
      ([url, request]) =>
        url === "http://localhost:8080/api/households/home-1/chores" && request?.method === "POST",
    )
    expect(JSON.parse(String(createRequest?.[1]?.body))).toMatchObject({
      title: "Clean Kitchen",
      categoryId: "category-1",
      defaultPriority: "NORMAL",
      difficulty: 3,
      schedule: expect.objectContaining({
        recurrenceRule: expect.stringMatching(/^FREQ=WEEKLY;BYDAY=(MO|TU|WE|TH|FR|SA|SU)$/),
        timezone: "America/Sao_Paulo",
        kind: "CALENDAR",
        assignmentStrategy: "ROUND_ROBIN",
        peopleNeeded: 1,
        fixedAssigneeUserId: null,
        participantUserIds: ["user-1", "user-2"],
      }),
    })
    expect(new Headers(createRequest?.[1]?.headers).get("X-CSRF-TOKEN")).toBe("chore-csrf")
  })

  it("loads and updates an existing chore through the shared form", async () => {
    await openHousehold()
    fetchMock
      .mockResolvedValueOnce(jsonResponse([savedChore]))
      .mockResolvedValueOnce(jsonResponse(options))
    await enterChores()
    await screen.findByRole("heading", { name: "Clean Kitchen" })

    fireEvent.click(screen.getByRole("button", { name: "Actions for Clean Kitchen" }))
    fetchMock
      .mockResolvedValueOnce(jsonResponse(options))
      .mockResolvedValueOnce(jsonResponse(savedChore))
      .mockResolvedValueOnce(jsonResponse(dashboard))
      .mockResolvedValueOnce(jsonResponse({ token: "edit-csrf", headerName: "X-CSRF-TOKEN" }))
      .mockResolvedValueOnce(jsonResponse({ ...savedChore, title: "Wipe Kitchen" }))
      .mockResolvedValueOnce(jsonResponse([{ ...savedChore, title: "Wipe Kitchen" }]))
      .mockResolvedValueOnce(jsonResponse(options))
    fireEvent.click(screen.getByRole("button", { name: "Edit" }))

    expect(await screen.findByRole("heading", { name: "Edit a chore" })).toBeTruthy()
    expect(await screen.findByDisplayValue("Clean Kitchen")).toBeTruthy()
    fireEvent.change(screen.getByDisplayValue("Clean Kitchen"), {
      target: { value: "Wipe Kitchen" },
    })
    fireEvent.click(screen.getByRole("button", { name: "Save changes" }))
    expect(await screen.findByRole("heading", { name: "Wipe Kitchen" })).toBeTruthy()

    const updateRequest = fetchMock.mock.calls.find(
      ([url, request]) =>
        url === "http://localhost:8080/api/households/home-1/chores/chore-1" &&
        request?.method === "PUT",
    )
    expect(JSON.parse(String(updateRequest?.[1]?.body))).toMatchObject({
      title: "Wipe Kitchen",
      categoryId: "category-1",
      schedule: {
        recurrenceRule: "FREQ=WEEKLY;BYDAY=MO",
        timezone: "America/Sao_Paulo",
        assignmentStrategy: "FIXED",
      },
    })
  })

  it("shows a clear inline message when recurring history blocks a one-time edit", async () => {
    await openHousehold()
    fetchMock
      .mockResolvedValueOnce(jsonResponse([savedChore]))
      .mockResolvedValueOnce(jsonResponse(options))
    await enterChores()
    await screen.findByRole("heading", { name: "Clean Kitchen" })

    fireEvent.click(screen.getByRole("button", { name: "Actions for Clean Kitchen" }))
    fetchMock
      .mockResolvedValueOnce(jsonResponse(options))
      .mockResolvedValueOnce(jsonResponse(savedChore))
      .mockResolvedValueOnce(jsonResponse(dashboard))
      .mockResolvedValueOnce(jsonResponse({ token: "edit-csrf", headerName: "X-CSRF-TOKEN" }))
      .mockResolvedValueOnce(
        jsonResponse(
          {
            message:
              "A recurring chore with existing assignment history cannot be converted to one-time. Create a separate one-time chore to preserve its history.",
          },
          400,
        ),
      )
    fireEvent.click(screen.getByRole("button", { name: "Edit" }))

    await screen.findByRole("heading", { name: "Edit a chore" })
    fireEvent.click(await screen.findByRole("button", { name: /^How often/ }))
    fireEvent.click(screen.getByRole("button", { name: /Just once/ }))
    fireEvent.click(screen.getByRole("button", { name: "Done" }))
    fireEvent.click(screen.getByRole("button", { name: "Save changes" }))

    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      "This chore has recurring assignment history and can't be changed to a one-time chore. Keep its recurring schedule or create a new one-time chore.",
    )
    expect(screen.getByRole("heading", { name: "Edit a chore" })).toBeTruthy()
    expect(screen.getByRole("button", { name: /^How often/ }).textContent).toContain("Just once")
    const updateRequest = fetchMock.mock.calls.find(
      ([url, request]) =>
        url === "http://localhost:8080/api/households/home-1/chores/chore-1" &&
        request?.method === "PUT",
    )
    expect(JSON.parse(String(updateRequest?.[1]?.body))).toMatchObject({
      schedule: { recurrenceRule: "FREQ=ONCE" },
    })
  })

  it("confirms archive, preserves the chore through the lifecycle API, and removes it from the active list", async () => {
    await openHousehold()
    fetchMock
      .mockResolvedValueOnce(jsonResponse([savedChore]))
      .mockResolvedValueOnce(jsonResponse(options))
    await enterChores()
    await screen.findByRole("heading", { name: "Clean Kitchen" })

    fireEvent.click(screen.getByRole("button", { name: "Actions for Clean Kitchen" }))
    fireEvent.click(screen.getByRole("button", { name: "Archive" }))
    expect(screen.getByRole("dialog", { name: "Archive chore?" })).toBeTruthy()
    expect(screen.getByText(/Its history will be preserved/)).toBeTruthy()
    fetchMock
      .mockResolvedValueOnce(jsonResponse({ token: "archive-csrf", headerName: "X-CSRF-TOKEN" }))
      .mockResolvedValueOnce(
        jsonResponse({ ...savedChore, active: false, archivedAt: "2026-09-27T12:00:00Z" }),
      )
      .mockResolvedValueOnce(jsonResponse([]))
      .mockResolvedValueOnce(jsonResponse(options))
    fireEvent.click(screen.getByRole("button", { name: "Archive" }))

    expect(await screen.findByText("No shared chores yet.")).toBeTruthy()
    expect(
      fetchMock.mock.calls.some(
        ([url, request]) =>
          url === "http://localhost:8080/api/households/home-1/chores/chore-1/archive" &&
          request?.method === "POST",
      ),
    ).toBe(true)
  })

  it("asks before discarding a dirty create form and lets the user keep editing", async () => {
    await openHousehold()
    fetchMock.mockResolvedValueOnce(jsonResponse([])).mockResolvedValueOnce(jsonResponse(options))
    await enterChores()
    await screen.findByText("No shared chores yet.")
    fetchMock.mockResolvedValueOnce(jsonResponse(options))
    fireEvent.click(screen.getAllByRole("button", { name: "Create chore" })[0])
    await screen.findByRole("heading", { name: "Create a chore" })

    fireEvent.change(await screen.findByLabelText("What needs doing?"), {
      target: { value: "New chore" },
    })
    fireEvent.click(screen.getByRole("button", { name: "Back" }))
    expect(screen.getByRole("dialog", { name: "Discard changes?" })).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Keep editing" }))
    expect(screen.getByRole("heading", { name: "Create a chore" })).toBeTruthy()

    fireEvent.click(screen.getByRole("button", { name: "Back" }))
    fireEvent.click(screen.getByRole("button", { name: "Discard" }))
    expect(await screen.findByRole("heading", { name: "Manage chores" })).toBeTruthy()
  })
})

describe("chore recurrence form", () => {
  beforeEach(() => {
    fetchMock.mockReset()
    stubAuthFeatures(fetchMock)
    clearCsrfToken()
    localStorage.clear()
    sessionStorage.clear()
  })

  afterEach(() => {
    cleanup()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
    clearCsrfToken()
  })

  async function openCreateForm() {
    await openHousehold()
    fetchMock
      .mockResolvedValueOnce(jsonResponse([]))
      .mockResolvedValueOnce(jsonResponse(options))
      .mockResolvedValueOnce(jsonResponse(options))
      .mockResolvedValueOnce(jsonResponse({ token: "chore-csrf", headerName: "X-CSRF-TOKEN" }))
      .mockResolvedValueOnce(jsonResponse({ id: "chore-1" }, 201))
      .mockResolvedValueOnce(jsonResponse([]))
      .mockResolvedValueOnce(jsonResponse(options))
    await enterChores()
    await screen.findByText("No shared chores yet.")
    fireEvent.click(screen.getAllByRole("button", { name: "Create chore" })[0])
    await screen.findByRole("heading", { name: "Create a chore" })
    fireEvent.change(await screen.findByLabelText("What needs doing?"), {
      target: { value: "Recycling" },
    })
  }

  async function submittedSchedule(method: "POST" | "PUT") {
    await screen.findByRole("heading", { name: "Manage chores" })
    const request = fetchMock.mock.calls.find(
      ([url, init]) =>
        String(url).startsWith("http://localhost:8080/api/households/home-1/chores") &&
        init?.method === method,
    )
    return JSON.parse(String(request?.[1]?.body)).schedule
  }

  async function openEditForm(recurrenceRule: string) {
    const chore = { ...savedChore, schedule: { ...savedChore.schedule, recurrenceRule } }
    await openHousehold()
    fetchMock
      .mockResolvedValueOnce(jsonResponse([chore]))
      .mockResolvedValueOnce(jsonResponse(options))
    await enterChores()
    await screen.findByRole("heading", { name: "Clean Kitchen" })
    fireEvent.click(screen.getByRole("button", { name: "Actions for Clean Kitchen" }))
    fetchMock
      .mockResolvedValueOnce(jsonResponse(options))
      .mockResolvedValueOnce(jsonResponse(chore))
      .mockResolvedValueOnce(jsonResponse(dashboard))
      .mockResolvedValueOnce(jsonResponse({ token: "edit-csrf", headerName: "X-CSRF-TOKEN" }))
      .mockResolvedValueOnce(jsonResponse(chore))
      .mockResolvedValueOnce(jsonResponse([chore]))
      .mockResolvedValueOnce(jsonResponse(options))
    fireEvent.click(screen.getByRole("button", { name: "Edit" }))
    await screen.findByRole("heading", { name: "Edit a chore" })
    await screen.findByDisplayValue("Clean Kitchen")
  }

  const howOften = () => screen.getByRole("button", { name: /^How often/ })

  function openCustom() {
    fireEvent.click(howOften())
    fireEvent.click(screen.getByRole("button", { name: /Custom…/ }))
    return screen.getByRole("dialog", { name: "Custom schedule" })
  }

  // Long: drives the whole flow in the rendered app; past 5 s on a loaded CI runner.
  it(
    "creates a seasonal weekly chore that ends after a number of times",
    { timeout: 15_000 },
    async () => {
      await openCreateForm()
      const custom = openCustom()
      for (const day of [
        "Monday",
        "Tuesday",
        "Wednesday",
        "Thursday",
        "Friday",
        "Saturday",
        "Sunday",
      ]) {
        const button = within(custom).getByRole("button", { name: day })
        if (button.getAttribute("aria-pressed") === "true") fireEvent.click(button)
      }
      fireEvent.click(within(custom).getByRole("button", { name: "Monday" }))
      fireEvent.click(within(custom).getByRole("button", { name: "Thursday" }))
      fireEvent.click(within(custom).getByRole("button", { name: "More (Repeat every)" }))
      fireEvent.click(within(custom).getByRole("switch", { name: /Active months/ }))
      for (const month of ["November", "December", "January", "February", "March"]) {
        fireEvent.click(within(custom).getByRole("button", { name: month }))
      }
      fireEvent.click(within(custom).getByRole("button", { name: "After N times" }))
      expect(within(custom).getByTestId("custom-summary").textContent).toBe(
        "Every 2 weeks on Mon and Thu, Nov to Mar, 10 times at 6:00 PM",
      )
      fireEvent.click(within(custom).getByRole("button", { name: "Use this schedule" }))
      fireEvent.click(screen.getByRole("button", { name: "Done" }))
      fireEvent.click(screen.getByRole("button", { name: "Create chore" }))

      expect(await submittedSchedule("POST")).toMatchObject({
        recurrenceRule: "FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,TH;BYMONTH=1,2,3,11,12;COUNT=10",
        endsOn: null,
      })
    },
  )

  it("won't use a custom schedule without a weekday", async () => {
    await openCreateForm()
    const custom = openCustom()
    for (const button of within(custom).getAllByRole("button", { pressed: true })) {
      if (/day$/.test(button.getAttribute("aria-label") ?? "")) fireEvent.click(button)
    }
    fireEvent.click(within(custom).getByRole("button", { name: "Use this schedule" }))
    expect(within(custom).getByRole("alert").textContent).toBe("Choose at least one day to repeat.")
  })

  it("edits a legacy every-3-weeks chore without changing its rule", async () => {
    await openEditForm("FREQ=WEEKLY;INTERVAL=3;BYDAY=WE")

    expect(howOften().textContent).toContain("Custom · Every 3 weeks on Wed")
    const custom = openCustom()
    expect(
      within(custom).getByRole("button", { name: "Weekly" }).getAttribute("aria-pressed"),
    ).toBe("true")
    expect(
      within(custom).getByRole("button", { name: "Wednesday" }).getAttribute("aria-pressed"),
    ).toBe("true")
    fireEvent.click(within(custom).getByRole("button", { name: "Back" }))
    fireEvent.click(screen.getByRole("button", { name: "Done" }))
    fireEvent.click(screen.getByRole("button", { name: "Save changes" }))

    expect(await submittedSchedule("PUT")).toMatchObject({
      recurrenceRule: "FREQ=WEEKLY;INTERVAL=3;BYDAY=WE",
    })
  })

  it("seeds a weekday when an edited monthly chore is switched to weekly", async () => {
    await openEditForm("FREQ=MONTHLY;BYMONTHDAY=31")

    expect(howOften().textContent).toContain("Every month · 31st")
    const custom = openCustom()
    fireEvent.click(within(custom).getByRole("button", { name: "Weekly" }))
    expect(
      within(custom).getByRole("button", { name: "Monday" }).getAttribute("aria-pressed"),
    ).toBe("true")
    expect(within(custom).getByTestId("custom-summary").textContent).toBe(
      "Weekly on Mon at 6:00 PM",
    )
  })

  it("keeps a schedule it cannot represent and shows it as Custom", async () => {
    await openEditForm("FREQ=WEEKLY;BYDAY=MO;BYSETPOS=1")

    expect(howOften().textContent).toContain("Custom")
    const custom = openCustom()
    expect(within(custom).getByText(/current schedule can't be shown here/)).toBeTruthy()
    fireEvent.click(within(custom).getByRole("button", { name: "Back" }))
    fireEvent.click(screen.getByRole("button", { name: "Done" }))
    fireEvent.click(screen.getByRole("button", { name: "Save changes" }))

    expect(await submittedSchedule("PUT")).toMatchObject({
      recurrenceRule: "FREQ=WEEKLY;BYDAY=MO;BYSETPOS=1",
    })
  })
})
