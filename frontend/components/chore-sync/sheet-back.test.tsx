// @vitest-environment jsdom
import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import "@/test/every-screen"
import { AppShell } from "./app-shell"
import { clearCsrfToken } from "@/lib/auth/api"
import type { AssignmentDTO } from "@/lib/household/chores"
import { stubAuthFeatures } from "../../test/stub-auth-features"
import { resetSheetHistory } from "@/lib/sheet-history"

const fetchMock = vi.fn<typeof fetch>()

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

const withActions: AssignmentDTO = {
  ...pending,
  actions: {
    canMove: false,
    canSkip: true,
    canUnskip: false,
    canReassign: false,
    moveEarliest: null,
    moveLatest: null,
    maxAssignees: 1,
  },
}

describe("Back with a sheet open (F56)", () => {
  beforeEach(() => {
    resetSheetHistory()
    fetchMock.mockReset()
    stubAuthFeatures(fetchMock)
    clearCsrfToken()
    localStorage.clear()
    sessionStorage.clear()
  })

  afterEach(() => {
    cleanup()
    resetSheetHistory()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
    clearCsrfToken()
  })

  function server(): Server {
    return {
      upcoming: [withActions],
      completed: [],
      listsFail: false,
      status: async () => statusOf(5),
      complete: async () => json(done),
    }
  }

  it("closes only the sheet and stays on My Chores", async () => {
    serve(server())
    await openMyChores()
    const entries = window.history.length

    fireEvent.click(screen.getByRole("button", { name: "More actions for Kitchen clean-up" }))
    await screen.findByRole("dialog")
    await waitFor(() => expect(window.history.length).toBe(entries + 1))

    await act(async () => {
      window.history.back()
    })

    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull())
    expect(screen.getByRole("heading", { name: "My chores." })).toBeTruthy()
    expect(window.history.state?.ddScreen).toBe("my-chores")
  })

  it("takes its entry back when closed from the sheet, so the next Back leaves as before", async () => {
    serve(server())
    await openMyChores()

    fireEvent.click(screen.getByRole("button", { name: "More actions for Kitchen clean-up" }))
    await screen.findByRole("dialog")
    await waitFor(() => expect(window.history.state?.ddSheet).toBeDefined())
    fireEvent.click(screen.getByRole("button", { name: "Close" }))

    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull())
    await waitFor(() => expect(window.history.state?.ddSheet).toBeUndefined())
    expect(window.history.state?.ddScreen).toBe("my-chores")

    // The next Back goes to Home, as it did before the sheet opened.
    await act(async () => {
      window.history.back()
    })
    await screen.findByRole("heading", { name: "Yours today" })
  })

  it("after Back closed the sheet, Forward doesn't strand you on its entry", async () => {
    serve(server())
    await openMyChores()

    fireEvent.click(screen.getByRole("button", { name: "More actions for Kitchen clean-up" }))
    await screen.findByRole("dialog")
    await waitFor(() => expect(window.history.state?.ddSheet).toBeDefined())
    await act(async () => {
      window.history.back()
    })
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull())

    // Forward reaches the closed sheet's entry: it steps back off it, to My Chores' own entry.
    const landed: unknown[] = []
    const record = (event: PopStateEvent) => landed.push(event.state)
    window.addEventListener("popstate", record)
    await act(async () => {
      window.history.forward()
    })
    await waitFor(() => expect(landed).toHaveLength(2))
    window.removeEventListener("popstate", record)
    expect((landed[0] as { ddSheet?: string }).ddSheet).toBeDefined()
    expect(window.history.state?.ddSheet).toBeUndefined()
    expect(window.history.state?.ddScreen).toBe("my-chores")
    expect(screen.queryByRole("dialog")).toBeNull()
    expect(screen.getByRole("heading", { name: "My chores." })).toBeTruthy()

    // So the next Back returns Home.
    await act(async () => {
      window.history.back()
    })
    await screen.findByRole("heading", { name: "Yours today" })
  })
})
