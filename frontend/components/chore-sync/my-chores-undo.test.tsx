// @vitest-environment jsdom
import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { useSyncExternalStore } from "react"
import { AppShell } from "./app-shell"
import { clearCsrfToken } from "@/lib/auth/api"
import type { AssignmentDTO } from "@/lib/household/chores"
import { stubAuthFeatures } from "../../test/stub-auth-features"

const fetchMock = vi.fn<typeof fetch>()

// Lets a test switch the active household under the screen (as a membership refresh would).
type ActiveOverride = null | { id: string; name: string; timezone: string; currentUserRole: string }
const activeOverride = {
  value: null as ActiveOverride,
  listeners: new Set<() => void>(),
  set(next: ActiveOverride) {
    this.value = next
    this.listeners.forEach((listener) => listener())
  },
}
vi.mock("@/lib/household/household-context", async (importOriginal) => {
  const real = await importOriginal<typeof import("@/lib/household/household-context")>()
  return {
    ...real,
    useHouseholds: () => {
      const value = real.useHouseholds()
      const override = useSyncExternalStore(
        (listener) => {
          activeOverride.listeners.add(listener)
          return () => activeOverride.listeners.delete(listener)
        },
        () => activeOverride.value,
      )
      return override
        ? { ...value, activeHousehold: { ...value.activeHousehold!, ...override } }
        : value
    },
  }
})

vi.mock("@/lib/notifications/push", () => ({
  browserPushEndpointFingerprint: vi.fn().mockResolvedValue("a".repeat(64)),
  inspectBrowserPushSubscription: vi
    .fn()
    .mockResolvedValue({ status: "unsupported", subscription: null }),
  inspectBrowserPushDevice: vi.fn().mockResolvedValue({
    permission: "unsupported",
    worker: "unsupported",
    subscription: "unknown",
  }),
  createBrowserPushSubscription: vi.fn(),
  prepareBrowserPushWorker: vi.fn().mockResolvedValue(undefined),
  requestBrowserNotificationPermission: vi.fn(),
  repairBrowserPushSubscription: vi.fn(),
  removeBrowserPushSubscription: vi.fn(),
  PushVapidKeyMismatchError: class extends Error {},
}))

const today = new Date().toISOString().slice(0, 10)
const user = {
  userId: "owner",
  displayName: "Olive",
  email: "olive@example.test",
  emailVerified: true,
  hasPassword: true,
  authProviders: ["PASSWORD"],
}
const household = {
  id: "home-1",
  name: "Test home",
  timezone: "UTC",
  currentUserRole: "OWNER",
  createdAt: "2026-09-25T12:00:00Z",
}

const pending: AssignmentDTO = {
  id: "kitchen",
  householdId: household.id,
  choreId: "chore-1",
  categoryName: "Kitchen",
  categoryIcon: "kitchen",
  title: "Kitchen clean-up",
  scheduledFor: today,
  dueAt: `${today}T23:00:00Z`,
  status: "PENDING",
  priority: "NORMAL",
  difficulty: 2,
  estimatedMinutes: null,
  assignees: [{ userId: user.userId, displayName: "Olive" }],
  canComplete: true,
  completedAt: null,
  completedByDisplayName: null,
  overdue: false,
}
const done: AssignmentDTO = {
  ...pending,
  status: "COMPLETED",
  canComplete: false,
  completedAt: `${today}T10:00:00Z`,
  completedByDisplayName: "Olive",
}

function json(payload: unknown, status = 200) {
  return new Response(JSON.stringify(payload), {
    status,
    headers: { "content-type": "application/json" },
  })
}

/** A fake server: each endpoint answers from these fields when it is called. */
type Server = {
  upcoming: AssignmentDTO[]
  completed: AssignmentDTO[]
  listsFail: boolean
  status: () => Promise<Response>
  complete: () => Promise<Response>
  uncomplete?: () => Promise<Response>
}

function statusOf(completedCount: number) {
  return json({ hasChores: true, personalWeek: { assignedCount: 9, completedCount } })
}

function serve(server: Server) {
  fetchMock.mockImplementation(async (input) => {
    const url = String(input)
    if (url.endsWith("/api/auth/me")) return json(user)
    if (url.endsWith("/api/auth/csrf")) return json({ token: "t", headerName: "X-CSRF-TOKEN" })
    if (url.endsWith("/api/households")) return json([household])
    if (url.endsWith("/dashboard")) {
      return json({
        weekSummary: { completedCount: 0, totalCount: 1, completionPercentage: 0 },
        today: server.upcoming,
        thisWeek: server.upcoming,
        overdue: [],
      })
    }
    if (url.includes("/my-chores?status=")) {
      if (server.listsFail) return json({ message: "Offline" }, 503)
      return json(url.includes("UPCOMING") ? server.upcoming : server.completed)
    }
    if (url.endsWith("/chore-status")) return server.status()
    if (url.endsWith("/assignments/kitchen/complete")) return server.complete()
    if (url.endsWith("/assignments/kitchen/uncomplete") && server.uncomplete) {
      return server.uncomplete()
    }
    if (url.endsWith("/api/notifications/preferences")) return json({ pushEnabled: false })
    if (url.endsWith("/api/notifications/unread-count")) return json({ count: 0 })
    return json({}, 404)
  })
}

async function openMyChores() {
  render(<AppShell initialScreen="dashboard" />)
  await screen.findByRole("heading", { name: "Yours today" }, { timeout: 3_000 })
  fireEvent.click(screen.getByRole("button", { name: "My Chores" }))
  await screen.findByRole("heading", { name: "My chores." })
  await screen.findByText("Kitchen clean-up")
}

const undoable: AssignmentDTO = { ...done, actions: { canUndo: true } as AssignmentDTO["actions"] }

describe("My Chores Undo (F1)", () => {
  beforeEach(() => {
    fetchMock.mockReset()
    stubAuthFeatures(fetchMock)
    clearCsrfToken()
    localStorage.clear()
    sessionStorage.clear()
  })

  afterEach(() => {
    cleanup()
    activeOverride.set(null)
    vi.useRealTimers()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
    clearCsrfToken()
  })

  it("shows Home's Undo toast after I did it, and Undo puts the chore back", async () => {
    const server: Server = {
      upcoming: [pending],
      completed: [],
      listsFail: false,
      status: async () => statusOf(5),
      complete: async () => json(undoable),
      uncomplete: async () => json(pending),
    }
    serve(server)
    await openMyChores()

    server.upcoming = []
    server.completed = [undoable]
    fireEvent.click(screen.getByRole("button", { name: /^I did it/ }))
    const toast = await screen.findByRole("status")
    expect(toast.textContent).toContain("Marked done")

    server.upcoming = [pending]
    server.completed = []
    fireEvent.click(within(toast).getByRole("button", { name: "Undo" }))

    await waitFor(() =>
      expect(
        fetchMock.mock.calls.some(([url]) =>
          String(url).endsWith("/assignments/kitchen/uncomplete"),
        ),
      ).toBe(true),
    )
    await waitFor(() => expect(screen.queryByRole("status")).toBeNull())
    expect(await screen.findByRole("button", { name: /^I did it/ })).toBeTruthy()
  })

  it("offers no Undo when the server says this person can't undo it", async () => {
    const server: Server = {
      upcoming: [pending],
      completed: [],
      listsFail: false,
      status: async () => statusOf(5),
      complete: async () => json({ ...done, actions: { canUndo: false } }),
    }
    serve(server)
    await openMyChores()

    server.upcoming = []
    server.completed = [done]
    await act(async () => {
      fireEvent.click(screen.getByRole("button", { name: /^I did it/ }))
    })
    await waitFor(() =>
      expect(
        fetchMock.mock.calls.some(([url]) => String(url).endsWith("/assignments/kitchen/complete")),
      ).toBe(true),
    )
    expect(screen.queryByRole("button", { name: "Undo" })).toBeNull()
  })

  it("keeps Undo after a failed Undo, and clears it once Undo works", async () => {
    let undoFails = true
    const server: Server = {
      upcoming: [pending],
      completed: [],
      listsFail: false,
      status: async () => statusOf(5),
      complete: async () => json(undoable),
      uncomplete: async () =>
        undoFails ? json({ message: "Try again shortly" }, 503) : json(pending),
    }
    serve(server)
    await openMyChores()

    server.upcoming = []
    server.completed = [undoable]
    fireEvent.click(screen.getByRole("button", { name: /^I did it/ }))
    fireEvent.click(within(await screen.findByRole("status")).getByRole("button", { name: "Undo" }))

    // The failure is shown on the row, and the toast still offers Undo.
    await screen.findByRole("alert")
    const retry = await screen.findByRole("status")
    expect(retry.textContent).toContain("Marked done")

    undoFails = false
    server.upcoming = [pending]
    server.completed = []
    fireEvent.click(within(retry).getByRole("button", { name: "Undo" }))

    await waitFor(() => expect(screen.queryByRole("status")).toBeNull())
    expect(await screen.findByRole("button", { name: /^I did it/ })).toBeTruthy()
    const undos = fetchMock.mock.calls.filter(([url]) =>
      String(url).endsWith("/assignments/kitchen/uncomplete"),
    )
    expect(undos).toHaveLength(2)
  })

  it("starts no reload for the old household when Undo lands after a household switch", async () => {
    let finishUndo: (response: Response) => void = () => undefined
    const server: Server = {
      upcoming: [pending],
      completed: [],
      listsFail: false,
      status: async () => statusOf(5),
      complete: async () => json(undoable),
      uncomplete: () => new Promise<Response>((resolve) => (finishUndo = resolve)),
    }
    serve(server)
    await openMyChores()

    server.upcoming = []
    server.completed = [undoable]
    fireEvent.click(screen.getByRole("button", { name: /^I did it/ }))
    fireEvent.click(within(await screen.findByRole("status")).getByRole("button", { name: "Undo" }))
    await waitFor(() =>
      expect(
        fetchMock.mock.calls.some(([url]) =>
          String(url).endsWith("/assignments/kitchen/uncomplete"),
        ),
      ).toBe(true),
    )

    // Household B takes over and loads; then A's lists would fail if asked again.
    const other = { ...pending, id: "bathroom", householdId: "home-2", title: "Bathroom scrub" }
    server.upcoming = [other]
    server.completed = []
    act(() => activeOverride.set({ ...household, id: "home-2", name: "Other home" }))
    expect(await screen.findByText("Bathroom scrub")).toBeTruthy()
    const homeOneLoads = () =>
      fetchMock.mock.calls.filter(([url]) => String(url).includes("/households/home-1/my-chores"))
        .length
    const before = homeOneLoads()
    server.listsFail = true

    await act(async () => {
      finishUndo(json(pending))
      await new Promise((resolve) => setTimeout(resolve, 50))
    })

    expect(homeOneLoads()).toBe(before)
    expect(screen.getByText("Bathroom scrub")).toBeTruthy()
    expect(screen.queryByText("Offline")).toBeNull()
  })
})
