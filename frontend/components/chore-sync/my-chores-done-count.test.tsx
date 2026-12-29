// @vitest-environment jsdom
import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import "@/test/every-screen"
import { AppShell } from "./app-shell"
import { clearCsrfToken } from "@/lib/auth/api"
import type { AssignmentDTO } from "@/lib/household/chores"
import { stubAuthFeatures } from "../../test/stub-auth-features"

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

function deferred() {
  let resolve!: (response: Response) => void
  const promise = new Promise<Response>((settle) => {
    resolve = settle
  })
  return { promise, resolve }
}

/** A fake server: each endpoint answers from these fields when it is called. */
type Server = {
  upcoming: AssignmentDTO[]
  completed: AssignmentDTO[]
  listsFail: boolean
  status: () => Promise<Response>
  complete: () => Promise<Response>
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
    if (url.endsWith("/api/notifications/preferences")) return json({ pushEnabled: false })
    if (url.endsWith("/api/notifications/unread-count")) return json({ count: 0 })
    return json({}, 404)
  })
}

function doneCounter() {
  return screen.getByLabelText("Chore totals").textContent ?? ""
}

function statusCalls() {
  return fetchMock.mock.calls.filter(([url]) => String(url).endsWith("/chore-status")).length
}

async function openMyChores() {
  render(<AppShell initialScreen="dashboard" />)
  await screen.findByRole("heading", { name: "Yours today" }, { timeout: 3_000 })
  fireEvent.click(screen.getByRole("button", { name: "My Chores" }))
  await screen.findByRole("heading", { name: "My chores." })
  await screen.findByText("Kitchen clean-up")
}

describe("My Chores DONE counter", () => {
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

  it("shows the server's refreshed count after a completion, not a local guess", async () => {
    const completion = deferred()
    // Every status request after the completion waits here, then gets its own response.
    let release!: () => void
    const gate = new Promise<void>((open) => {
      release = open
    })
    const server: Server = {
      upcoming: [pending],
      completed: [],
      listsFail: false,
      status: async () => statusOf(5),
      complete: () => completion.promise,
    }
    serve(server)
    await openMyChores()
    await waitFor(() => expect(doneCounter()).toContain("5DONE"))

    fireEvent.click(screen.getByRole("button", { name: /^I did it/ }))
    // The server decides; 9 (not 5 + 1) proves nothing is added up here.
    server.status = () => gate.then(() => statusOf(9))
    server.upcoming = []
    server.completed = [done]
    await act(async () => completion.resolve(json(done)))

    await waitFor(() => expect(doneCounter()).toContain("—DONE"))
    expect(doneCounter()).not.toContain("6DONE")
    await act(async () => release())
    await waitFor(() => expect(doneCounter()).toContain("9DONE"))
  })

  it("doesn't count a completion twice when a refresh already included it", async () => {
    const completion = deferred()
    let count = 5
    const server: Server = {
      upcoming: [pending],
      completed: [],
      listsFail: false,
      status: async () => statusOf(count),
      complete: () => completion.promise,
    }
    serve(server)
    await openMyChores()
    await waitFor(() => expect(doneCounter()).toContain("5DONE"))

    fireEvent.click(screen.getByRole("button", { name: /^I did it/ }))
    // The server has committed it; a focus refresh brings 6 before the POST answer arrives.
    count = 6
    server.upcoming = []
    server.completed = [done]
    const before = statusCalls()
    fireEvent.focus(window)
    await waitFor(() => expect(statusCalls()).toBeGreaterThan(before))
    await waitFor(() => expect(doneCounter()).toContain("6DONE"))

    const beforeAnswer = statusCalls()
    await act(async () => completion.resolve(json(done)))
    // The completion asks the server again rather than adding one to what it has.
    await waitFor(() => expect(statusCalls()).toBeGreaterThan(beforeAnswer))
    await waitFor(() => expect(doneCounter()).toContain("6DONE"))
    expect(doneCounter()).not.toContain("7DONE")
  })

  it("Retry brings DONE back along with the list", async () => {
    const server: Server = {
      upcoming: [pending],
      completed: [],
      listsFail: false,
      status: async () => statusOf(5),
      complete: async () => json(done),
    }
    serve(server)
    await openMyChores()
    await waitFor(() => expect(doneCounter()).toContain("5DONE"))

    // Offline right after completing: the list reload and the count refresh both fail.
    server.listsFail = true
    server.status = async () => json({ message: "Offline" }, 503)
    fireEvent.click(screen.getByRole("button", { name: /^I did it/ }))
    const retry = await screen.findByRole("button", { name: "Retry" })
    await waitFor(() => expect(doneCounter()).toContain("—DONE"))

    server.listsFail = false
    server.upcoming = []
    server.completed = [done]
    server.status = async () => statusOf(6)
    fireEvent.click(retry)

    await waitFor(() => expect(screen.queryByRole("button", { name: "Retry" })).toBeNull())
    await waitFor(() => expect(doneCounter()).toContain("6DONE"))
  })

  it("loads again by itself when the connection returns", async () => {
    const server: Server = {
      upcoming: [pending],
      completed: [],
      listsFail: true,
      status: async () => statusOf(5),
      complete: async () => json(done),
    }
    serve(server)
    render(<AppShell initialScreen="dashboard" />)
    await screen.findByRole("heading", { name: "Yours today" }, { timeout: 3_000 })
    fireEvent.click(screen.getByRole("button", { name: "My Chores" }))
    await screen.findByRole("button", { name: "Try again" })

    server.listsFail = false
    // The screen may not listen yet when "Try again" shows, so the connection returns until it does.
    await waitFor(() => {
      fireEvent(window, new Event("online"))
      expect(screen.getByText("Kitchen clean-up")).toBeTruthy()
    })
    expect(screen.queryByRole("button", { name: "Try again" })).toBeNull()
  })

  it("brings DONE back when the connection returns, also when only the count failed", async () => {
    const server: Server = {
      upcoming: [pending],
      completed: [],
      listsFail: false,
      status: async () => statusOf(5),
      complete: async () => json(done),
    }
    serve(server)
    await openMyChores()
    await waitFor(() => expect(doneCounter()).toContain("5DONE"))

    server.status = async () => json({ message: "Offline" }, 503)
    fireEvent.focus(window)
    await waitFor(() => expect(doneCounter()).toContain("—DONE"))

    server.status = async () => statusOf(6)
    await waitFor(() => {
      fireEvent(window, new Event("online"))
      expect(doneCounter()).toContain("6DONE")
    })
  })
})
