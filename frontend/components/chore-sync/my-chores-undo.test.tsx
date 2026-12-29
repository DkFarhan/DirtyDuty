// @vitest-environment jsdom
import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { useSyncExternalStore } from "react"
import "@/test/every-screen"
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
  complete: (assignmentId: string) => Promise<Response>
  uncomplete?: (assignmentId: string) => Promise<Response>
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
    const action = url.match(/\/assignments\/([^/]+)\/(complete|uncomplete)$/)
    if (action?.[2] === "complete") return server.complete(action[1])
    if (action?.[2] === "uncomplete" && server.uncomplete) return server.uncomplete(action[1])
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

  it("puts a chore that couldn't be saved back where it was, not at the end", async () => {
    const fail = new Map<string, () => void>()
    const server: Server = {
      upcoming: [
        pending,
        { ...pending, id: "bins", title: "Bins" },
        { ...pending, id: "hall", title: "Hall" },
      ],
      completed: [],
      listsFail: false,
      status: async () => statusOf(5),
      complete: (id) =>
        new Promise((resolve) => fail.set(id, () => resolve(json({ message: "Offline" }, 503)))),
    }
    serve(server)
    await openMyChores()

    server.listsFail = true
    // Two at once: the second starts while the first is off the list.
    fireEvent.click(screen.getByRole("button", { name: /^I did it: Kitchen/ }))
    fireEvent.click(screen.getByRole("button", { name: /^I did it: Bins/ }))
    await waitFor(() => expect(fail.size).toBe(2))
    const listed = () =>
      screen
        .getAllByRole("button", { name: /^I did it/ })
        .map((button) => button.getAttribute("aria-label")!.match(/Kitchen|Bins|Hall/)?.[0])
    fail.get("kitchen")!()
    await waitFor(() => expect(listed()).toEqual(["Kitchen", "Hall"]))
    fail.get("bins")!()
    await waitFor(() => expect(listed()).toEqual(["Kitchen", "Bins", "Hall"]))
  })

  it("a double tap finishes one chore, not the next one that slides into its place", async () => {
    const completed: string[] = []
    serve({
      upcoming: [pending, { ...pending, id: "bins", title: "Bins" }],
      completed: [],
      listsFail: false,
      status: async () => statusOf(5),
      complete: async (id) => {
        completed.push(id)
        return json({ ...undoable, id })
      },
    })
    await openMyChores()

    const spot = { detail: 1, clientX: 180, clientY: 420 }
    fireEvent.click(screen.getAllByRole("button", { name: /^I did it/ })[0], spot)
    fireEvent.click(screen.getAllByRole("button", { name: /^I did it/ })[0], spot)

    await screen.findByRole("status")
    expect(completed).toEqual(["kitchen"])
  })

  it("lets a chore be tried again at once after it couldn't be saved", async () => {
    let tries = 0
    serve({
      upcoming: [pending],
      completed: [],
      listsFail: false,
      status: async () => statusOf(5),
      complete: async () => (++tries === 1 ? json({ message: "Offline" }, 503) : json(undoable)),
    })
    await openMyChores()

    const now = vi.spyOn(performance, "now").mockReturnValue(1000)
    const spot = { detail: 1, clientX: 180, clientY: 420 }
    fireEvent.click(screen.getByRole("button", { name: /^I did it/ }), spot)
    await screen.findAllByRole("alert")
    now.mockReturnValue(1300)
    fireEvent.click(screen.getByRole("button", { name: /^I did it/ }), spot)
    await waitFor(() => expect(tries).toBe(2))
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
  const bathroom: AssignmentDTO = {
    ...pending,
    id: "bathroom",
    choreId: "chore-2",
    title: "Bathroom scrub",
  }
  const bathroomUndoable: AssignmentDTO = { ...undoable, ...bathroom, status: "COMPLETED" }
  const called = (path: string) => fetchMock.mock.calls.some(([url]) => String(url).endsWith(path))
  const doIt = (title: string) => {
    const buttons = screen.getAllByRole("button", { name: /^I did it/ })
    const button = buttons.find((candidate) =>
      candidate.closest("article, li, [data-assignment-id]")?.textContent?.includes(title),
    )
    if (!button) throw new Error(`No I did it button for ${title}`)
    fireEvent.click(button)
  }

  it("keeps the new household's toast when the old household's completion answers late", async () => {
    let finishComplete: (response: Response) => void = () => undefined
    const server: Server = {
      upcoming: [pending],
      completed: [],
      listsFail: false,
      status: async () => statusOf(5),
      complete: (id) =>
        id === "kitchen"
          ? new Promise<Response>((resolve) => (finishComplete = resolve))
          : Promise.resolve(json({ ...bathroomUndoable, householdId: "home-2" })),
      uncomplete: async () => json(pending),
    }
    serve(server)
    await openMyChores()

    // Household A: I did it, but the answer is slow.
    fireEvent.click(screen.getByRole("button", { name: /^I did it/ }))
    await waitFor(() => expect(called("/assignments/kitchen/complete")).toBe(true))

    // Household B takes over, and its chore is done with its own Undo toast.
    const other = { ...bathroom, householdId: "home-2" }
    server.upcoming = [other]
    server.completed = []
    act(() => activeOverride.set({ ...household, id: "home-2", name: "Other home" }))
    expect(await screen.findByText("Bathroom scrub")).toBeTruthy()
    server.upcoming = []
    server.completed = [{ ...bathroomUndoable, householdId: "home-2" }]
    fireEvent.click(screen.getByRole("button", { name: /^I did it/ }))
    await screen.findByRole("status")

    // A's answer lands now: it publishes no toast, so B's Undo stays. (Not inside act(): the
    // switched-away household's settling work never lets an async act() finish in jsdom.)
    finishComplete(json(undoable))
    await new Promise((resolve) => setTimeout(resolve, 50))
    const toast = screen.getByRole("status")
    fireEvent.click(within(toast).getByRole("button", { name: "Undo" }))
    await waitFor(() => expect(called("/assignments/bathroom/uncomplete")).toBe(true))
    expect(called("/assignments/kitchen/uncomplete")).toBe(false)
  })

  it("keeps a newer chore's Undo toast when an older chore's Undo fails", async () => {
    let failKitchenUndo: (response: Response) => void = () => undefined
    const server: Server = {
      upcoming: [pending, bathroom],
      completed: [],
      listsFail: false,
      status: async () => statusOf(5),
      complete: async (id) => json(id === "kitchen" ? undoable : bathroomUndoable),
      uncomplete: (id) =>
        id === "kitchen"
          ? new Promise<Response>((resolve) => (failKitchenUndo = resolve))
          : Promise.resolve(json(bathroom)),
    }
    serve(server)
    await openMyChores()
    await screen.findByText("Bathroom scrub")

    // Complete A, and start Undo A (its answer is slow).
    server.upcoming = [bathroom]
    server.completed = [undoable]
    doIt("Kitchen clean-up")
    fireEvent.click(within(await screen.findByRole("status")).getByRole("button", { name: "Undo" }))
    await waitFor(() => expect(called("/assignments/kitchen/uncomplete")).toBe(true))

    // Complete B: its toast takes over.
    server.upcoming = []
    server.completed = [undoable, bathroomUndoable]
    doIt("Bathroom scrub")
    await waitFor(() => expect(called("/assignments/bathroom/complete")).toBe(true))
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, 20))
    })

    // Undo A fails: B's toast stays, so Undo undoes B, and then the toast goes.
    await act(async () => {
      failKitchenUndo(json({ message: "Try again shortly" }, 503))
      await new Promise((resolve) => setTimeout(resolve, 50))
    })
    const toast = screen.getByRole("status")
    server.upcoming = [bathroom]
    server.completed = [undoable]
    fireEvent.click(within(toast).getByRole("button", { name: "Undo" }))
    await waitFor(() => expect(called("/assignments/bathroom/uncomplete")).toBe(true))
    await waitFor(() => expect(screen.queryByRole("status")).toBeNull())
    expect(
      fetchMock.mock.calls.filter(([url]) =>
        String(url).endsWith("/assignments/kitchen/uncomplete"),
      ),
    ).toHaveLength(1)
  })
  const undoCalls = (id: string) =>
    fetchMock.mock.calls.filter(([url]) => String(url).endsWith(`/assignments/${id}/uncomplete`))
      .length
  const settle = () => new Promise((resolve) => setTimeout(resolve, 50))

  it("drops the Undo toast when the household changes, and doesn't bring it back", async () => {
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
    await screen.findByRole("status")

    // Away to household B: no toast there.
    server.upcoming = [{ ...bathroom, householdId: "home-2" }]
    server.completed = []
    act(() => activeOverride.set({ ...household, id: "home-2", name: "Other home" }))
    expect(await screen.findByText("Bathroom scrub")).toBeTruthy()
    expect(screen.queryByRole("status")).toBeNull()

    // Back to household A: its chore is still done, but the old Undo offer is gone.
    server.upcoming = []
    server.completed = [undoable]
    act(() => activeOverride.set(null))
    await waitFor(() => expect(screen.queryByText("Bathroom scrub")).toBeNull())
    await settle()
    expect(screen.queryByRole("status")).toBeNull()
  })

  it("keeps the newest tap's toast when an older tap's answer lands last", async () => {
    const finish: Record<string, (response: Response) => void> = {}
    const server: Server = {
      upcoming: [pending, bathroom],
      completed: [],
      listsFail: false,
      status: async () => statusOf(5),
      complete: (id) => new Promise<Response>((resolve) => (finish[id] = resolve)),
      uncomplete: async (id) => json(id === "kitchen" ? pending : bathroom),
    }
    serve(server)
    await openMyChores()
    await screen.findByText("Bathroom scrub")

    // Tap A, then B; both answers are slow.
    server.upcoming = []
    server.completed = [undoable, bathroomUndoable]
    doIt("Kitchen clean-up")
    doIt("Bathroom scrub")
    await waitFor(() => expect(finish.kitchen && finish.bathroom).toBeTruthy())

    // B answers first: its toast.
    finish.bathroom(json(bathroomUndoable))
    await screen.findByRole("status")

    // A answers last: it publishes nothing, so B keeps its Undo.
    finish.kitchen(json(undoable))
    await settle()
    fireEvent.click(within(screen.getByRole("status")).getByRole("button", { name: "Undo" }))
    await waitFor(() => expect(undoCalls("bathroom")).toBe(1))
    expect(undoCalls("kitchen")).toBe(0)
  })

  it("doesn't let an older Undo clear the toast of the chore's later completion", async () => {
    let finishFirstUndo: (response: Response) => void = () => undefined
    const server: Server = {
      upcoming: [pending, bathroom],
      completed: [],
      listsFail: false,
      status: async () => statusOf(5),
      complete: async (id) => json(id === "kitchen" ? undoable : bathroomUndoable),
      uncomplete: (id) =>
        id === "kitchen" && undoCalls("kitchen") === 1
          ? new Promise<Response>((resolve) => (finishFirstUndo = resolve))
          : Promise.resolve(json(pending)),
    }
    serve(server)
    await openMyChores()
    await screen.findByText("Bathroom scrub")

    // Complete A, and start Undo A (the server restores A, but its answer is slow).
    server.upcoming = [bathroom]
    server.completed = [undoable]
    doIt("Kitchen clean-up")
    fireEvent.click(within(await screen.findByRole("status")).getByRole("button", { name: "Undo" }))
    await waitFor(() => expect(undoCalls("kitchen")).toBe(1))

    // Completing B reloads the lists, which now show A pending again; complete A again.
    server.upcoming = [pending]
    server.completed = [bathroomUndoable]
    doIt("Bathroom scrub")
    await waitFor(() =>
      expect(
        screen
          .queryAllByRole("button", { name: /^I did it/ })
          .some((button) =>
            button.closest("article, li, [data-assignment-id]")?.textContent?.includes("Kitchen"),
          ),
      ).toBe(true),
    )
    server.upcoming = []
    server.completed = [undoable, bathroomUndoable]
    doIt("Kitchen clean-up")
    await waitFor(() =>
      expect(
        fetchMock.mock.calls.filter(([url]) =>
          String(url).endsWith("/assignments/kitchen/complete"),
        ).length,
      ).toBe(2),
    )
    await screen.findByRole("status")

    // The first Undo answers now: the re-completion's toast stays, and its Undo still works.
    finishFirstUndo(json(pending))
    await settle()
    fireEvent.click(within(screen.getByRole("status")).getByRole("button", { name: "Undo" }))
    await waitFor(() => expect(undoCalls("kitchen")).toBe(2))
  })
})
