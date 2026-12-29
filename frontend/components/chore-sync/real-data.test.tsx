// @vitest-environment jsdom

import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import "@/test/every-screen"
import { AppShell } from "./app-shell"
import { clearCsrfToken } from "@/lib/auth/api"
import type { HouseholdDashboard } from "@/lib/household/chores"
import { stubAuthFeatures } from "../../test/stub-auth-features"
import { getLocalDateKey, WEEK_SUMMARY_TEMPLATES } from "./week-summary"

const fetchMock = vi.fn<typeof fetch>()
const pushMocks = vi.hoisted(() => ({
  inspect: vi.fn(),
  inspectDevice: vi.fn(),
  create: vi.fn(),
  remove: vi.fn(),
  prepareWorker: vi.fn(),
  requestPermission: vi.fn(),
  repair: vi.fn(),
  fingerprint: vi.fn(),
}))
vi.mock("@/lib/notifications/push", () => ({
  browserPushEndpointFingerprint: pushMocks.fingerprint,
  inspectBrowserPushSubscription: pushMocks.inspect,
  inspectBrowserPushDevice: pushMocks.inspectDevice,
  createBrowserPushSubscription: pushMocks.create,
  prepareBrowserPushWorker: pushMocks.prepareWorker,
  requestBrowserNotificationPermission: pushMocks.requestPermission,
  repairBrowserPushSubscription: pushMocks.repair,
  removeBrowserPushSubscription: pushMocks.remove,
  PushVapidKeyMismatchError: class extends Error {},
}))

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
const pendingAssignment: import("@/lib/household/chores").AssignmentDTO = {
  id: "assignment-1",
  householdId: household.id,
  choreId: "chore-1",
  categoryName: "Kitchen",
  categoryIcon: "🍽️",
  title: "Clean Kitchen",
  scheduledFor: "2026-09-27T18:00:00Z",
  dueAt: "2026-09-27T18:00:00Z",
  status: "PENDING",
  priority: "HIGH",
  difficulty: 3,
  estimatedMinutes: 20,
  // Jahid's own (a shared turn would ask "Who did it?" first, covered in who-did-it.test.tsx).
  assignees: [{ userId: user.userId, displayName: "Jahid" }],
  canComplete: true,
  completedAt: null,
  completedByDisplayName: null,
  overdue: true,
}
const dashboard = {
  weekSummary: { completedCount: 1, totalCount: 2, completionPercentage: 50 },
  today: [pendingAssignment],
  thisWeek: [pendingAssignment],
  overdue: [],
}

function jsonResponse(payload: unknown, status = 200) {
  return new Response(JSON.stringify(payload), {
    status,
    headers: { "content-type": "application/json" },
  })
}

function personalWeekSection() {
  return screen.getByText("YOUR WEEK").closest("section")!
}

async function startAtDashboard(
  data: Partial<HouseholdDashboard> = dashboard,
  householdData = household,
) {
  fetchMock.mockImplementation(async (input) => {
    const url = String(input)
    if (url.endsWith("/api/auth/me")) return jsonResponse(user)
    if (url.endsWith("/api/households")) return jsonResponse([householdData])
    if (url.endsWith(`/api/households/${householdData.id}/dashboard`))
      return jsonResponse({ ...dashboard, ...data })
    if (url.endsWith("/api/notifications/preferences")) return jsonResponse({ pushEnabled: false })
    if (url.endsWith("/api/notifications/unread-count")) return jsonResponse({ count: 0 })
    return jsonResponse({}, 404)
  })
  render(<AppShell />)
  await screen.findByRole("heading", { name: "Yours today" }, { timeout: 3_000 })
}

describe("server-backed chore data", () => {
  beforeEach(() => {
    fetchMock.mockReset()
    pushMocks.inspect.mockReset().mockResolvedValue({ status: "unsupported", subscription: null })
    pushMocks.inspectDevice.mockReset().mockResolvedValue({
      permission: "unsupported",
      worker: "unsupported",
      subscription: "unknown",
    })
    pushMocks.create.mockReset()
    pushMocks.remove.mockReset()
    pushMocks.prepareWorker.mockReset().mockResolvedValue(undefined)
    pushMocks.requestPermission.mockReset().mockResolvedValue("granted")
    pushMocks.repair.mockReset()
    pushMocks.fingerprint.mockReset().mockResolvedValue("a".repeat(64))
    stubAuthFeatures(fetchMock)
    clearCsrfToken()
    localStorage.clear()
    sessionStorage.clear()
  })

  afterEach(() => {
    cleanup()
    vi.useRealTimers()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
    clearCsrfToken()
  })

  it("renders live dashboard summary and assignment data, then completes and refreshes it", async () => {
    const timezoneBoundaryAssignment = pendingAssignment
    await startAtDashboard({
      ...dashboard,
      today: [timezoneBoundaryAssignment],
      thisWeek: [timezoneBoundaryAssignment],
      overdue: [timezoneBoundaryAssignment],
    })

    expect(screen.getByText("1 of 2 chores completed")).toBeTruthy()
    // Shown once, in Yours today, even though it is both today's and overdue.
    expect(screen.getAllByRole("heading", { name: "Clean Kitchen" })).toHaveLength(1)
    expect(screen.getAllByText(/^Overdue · was due /)).toHaveLength(1)
    const scheduledDay = new Intl.DateTimeFormat(undefined, {
      weekday: "short",
      month: "short",
      day: "numeric",
      timeZone: "UTC",
    }).format(new Date(Date.UTC(2026, 8, 27, 12)))
    const dueAt = timezoneBoundaryAssignment.dueAt
    if (dueAt === null) throw new Error("The timezone-boundary fixture requires a due time.")
    const householdTime = new Intl.DateTimeFormat(undefined, {
      hour: "numeric",
      minute: "2-digit",
      timeZone: household.timezone,
    }).format(new Date(dueAt))
    const assignmentCard = screen.getByRole("heading", { name: "Clean Kitchen" }).closest("article")
    expect(assignmentCard?.textContent).toContain(`${scheduledDay} · ${householdTime}`)
    expect(screen.queryByText("Bathroom Cleaning")).toBeNull()

    fetchMock
      .mockResolvedValueOnce(jsonResponse({ token: "complete-csrf", headerName: "X-CSRF-TOKEN" }))
      .mockResolvedValueOnce(jsonResponse({ ...pendingAssignment, status: "COMPLETED" }))
      .mockResolvedValueOnce(
        jsonResponse({
          weekSummary: { completedCount: 2, totalCount: 2, completionPercentage: 100 },
          today: [
            {
              ...pendingAssignment,
              status: "COMPLETED",
              canComplete: false,
              completedByDisplayName: "Jahid",
            },
          ],
          thisWeek: [],
          overdue: [],
        }),
      )
    fireEvent.click(screen.getByRole("button", { name: /^I did it/ }))

    expect(await screen.findByText("2 of 2 chores completed")).toBeTruthy()
    expect(
      fetchMock.mock.calls.some(
        ([url, request]) =>
          url === "http://localhost:8080/api/households/home-1/assignments/assignment-1/complete" &&
          request?.method === "POST",
      ),
    ).toBe(true)
    const completeRequest = fetchMock.mock.calls.find(([, request]) => request?.method === "POST")
    expect(new Headers(completeRequest?.[1]?.headers).get("X-CSRF-TOKEN")).toBe("complete-csrf")
  })

  it("shows Dashboard's initial API error and recovers after retry", async () => {
    let dashboardRequests = 0
    fetchMock.mockImplementation(async (input) => {
      const url = String(input)
      if (url.endsWith("/api/auth/me")) return jsonResponse(user)
      if (url.endsWith("/api/households")) return jsonResponse([household])
      if (url.endsWith("/api/households/home-1/dashboard")) {
        dashboardRequests += 1
        return dashboardRequests === 1
          ? jsonResponse({ message: "Unavailable." }, 500)
          : jsonResponse(dashboard)
      }
      if (url.endsWith("/api/notifications/preferences"))
        return jsonResponse({ pushEnabled: false })
      if (url.endsWith("/api/notifications/unread-count")) return jsonResponse({ count: 0 })
      return jsonResponse({}, 404)
    })
    render(<AppShell initialScreen="dashboard" />)

    expect(await screen.findByRole("alert", {}, { timeout: 3_000 })).toHaveProperty(
      "textContent",
      "Something went wrong. Please try again.",
    )
    expect(screen.getByRole("button", { name: "Try again" })).toBeTruthy()
    expect(screen.queryByRole("heading", { name: "Yours today" })).toBeNull()

    fireEvent.click(screen.getByRole("button", { name: "Try again" }))

    expect(await screen.findByRole("heading", { name: "Yours today" })).toBeTruthy()
    expect(screen.getByText("1 of 2 chores completed")).toBeTruthy()
    expect(dashboardRequests).toBe(2)
  })

  it("shows chore completion immediately and restores it when the server rejects the request", async () => {
    await startAtDashboard()
    let finishCompletion!: (response: Response) => void
    fetchMock
      .mockResolvedValueOnce(jsonResponse({ token: "complete-csrf", headerName: "X-CSRF-TOKEN" }))
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            finishCompletion = resolve
          }),
      )

    fireEvent.click(screen.getByRole("button", { name: /^I did it/ }))

    await waitFor(() => expect(finishCompletion).toBeTypeOf("function"))
    expect(screen.getByText("2 of 2 chores completed")).toBeTruthy()
    expect(screen.queryByRole("button", { name: /^I did it/ })).toBeNull()

    finishCompletion(jsonResponse({ message: "Completion rejected." }, 500))
    await waitFor(() => {
      expect(screen.getByText("1 of 2 chores completed")).toBeTruthy()
      expect(screen.getByRole("button", { name: /^I did it/ })).toBeTruthy()
      expect(screen.getByRole("alert").textContent).toContain("Something went wrong.")
    })
  })

  it("keeps a successful completion when the background dashboard refresh fails", async () => {
    await startAtDashboard()
    fetchMock
      .mockResolvedValueOnce(jsonResponse({ token: "complete-csrf", headerName: "X-CSRF-TOKEN" }))
      .mockResolvedValueOnce(
        jsonResponse({ ...pendingAssignment, status: "COMPLETED", canComplete: false }),
      )
      .mockResolvedValueOnce(jsonResponse({ message: "Refresh failed." }, 500))

    fireEvent.click(screen.getByRole("button", { name: /^I did it/ }))

    await waitFor(() => {
      expect(screen.getByText("2 of 2 chores completed")).toBeTruthy()
      expect(screen.queryByRole("button", { name: /^I did it/ })).toBeNull()
    })
  })

  it("shows dashboard recovery and syncs a missing subscription after explicit action", async () => {
    const browserSubscription = {
      endpoint: "https://push.example.test/new-endpoint",
      expirationTime: null,
      options: { applicationServerKey: null, userVisibleOnly: true },
      getKey: () => null,
      unsubscribe: async () => true,
      toJSON: () => ({ keys: { p256dh: "public-key", auth: "auth-secret" } }),
    } satisfies PushSubscription
    pushMocks.inspect.mockResolvedValue({ status: "missing", subscription: null })
    pushMocks.inspectDevice.mockResolvedValue({
      permission: "granted",
      worker: "ready",
      subscription: "missing",
    })
    pushMocks.create.mockResolvedValue(browserSubscription)
    fetchMock.mockImplementation(async (input) => {
      const url = String(input)
      if (url.endsWith("/api/auth/me")) return jsonResponse(user)
      if (url.endsWith("/api/auth/providers"))
        return jsonResponse({ google: false, passwordReset: false })
      if (url.endsWith("/api/households")) return jsonResponse([household])
      if (url.endsWith("/api/households/home-1/dashboard")) return jsonResponse(dashboard)
      if (url.endsWith("/api/notifications/preferences")) return jsonResponse({ pushEnabled: true })
      if (url.endsWith("/api/notifications/unread-count")) return jsonResponse({ count: 0 })
      if (url.endsWith("/api/notifications/push/public-key"))
        return jsonResponse({ available: true, publicKey: "vapid-key" })
      if (url.endsWith("/api/auth/csrf"))
        return jsonResponse({ token: "push-recovery-csrf", headerName: "X-CSRF-TOKEN" })
      if (url.endsWith("/api/notifications/push-subscriptions/confirm"))
        return jsonResponse({
          status: "CONFIRMED",
          lastClientConfirmedAt: new Date().toISOString(),
        })
      if (url.endsWith("/api/notifications/push-subscriptions"))
        return new Response(null, { status: 204 })
      return jsonResponse({}, 404)
    })

    render(<AppShell initialScreen="dashboard" />)
    await screen.findByRole("heading", { name: "Yours today" }, { timeout: 3_000 })
    const status = await screen.findByRole("region", { name: "Push notification status" })
    expect(within(status).getByText(/no longer has a push subscription/i)).toBeTruthy()
    expect(pushMocks.create).not.toHaveBeenCalled()

    fireEvent.click(within(status).getByRole("button", { name: "Restore notifications" }))

    await waitFor(() =>
      expect(
        fetchMock.mock.calls.some(
          ([url, request]) =>
            String(url).endsWith("/api/notifications/push-subscriptions/confirm") &&
            request?.method === "POST",
        ),
      ).toBe(true),
    )
    expect(screen.queryByRole("region", { name: "Push notification status" })).toBeNull()
    expect(pushMocks.prepareWorker).toHaveBeenCalled()
    expect(pushMocks.create).toHaveBeenCalledWith("vapid-key")
    const subscribeRequest = fetchMock.mock.calls.find(
      ([url, request]) =>
        String(url).endsWith("/api/notifications/push-subscriptions") && request?.method === "PUT",
    )
    expect(subscribeRequest).toBeTruthy()
    expect(JSON.parse(String(subscribeRequest?.[1]?.body))).toEqual({
      endpoint: browserSubscription.endpoint,
      publicKey: "public-key",
      authSecret: "auth-secret",
    })
    expect(
      fetchMock.mock.calls.some(
        ([url, request]) =>
          String(url).endsWith("/api/notifications/push-subscriptions/confirm") &&
          request?.method === "POST",
      ),
    ).toBe(true)
  })

  it("shows personal weekly progress and metrics from only the current user's assignments", async () => {
    const otherMemberAssignment = {
      ...pendingAssignment,
      id: "assignment-other",
      status: "COMPLETED" as const,
      assignees: [{ userId: "user-2", displayName: "Ahmed" }],
    }
    const personalAssignments = Array.from({ length: 9 }, (_, index) => ({
      ...pendingAssignment,
      id: `personal-assignment-${index}`,
      status: index < 4 ? ("COMPLETED" as const) : ("PENDING" as const),
      overdue: index === 5,
      // Only the overdue one is past its deadline: the screen reads that by the clock too.
      dueAt: index === 5 ? pendingAssignment.dueAt : null,
    }))
    await startAtDashboard({
      weekSummary: { completedCount: 1, totalCount: 2, completionPercentage: 50 },
      today: [personalAssignments[4], personalAssignments[5]],
      thisWeek: [...personalAssignments, otherMemberAssignment],
      overdue: [personalAssignments[5]],
    })

    expect(screen.getByText("4 of 9 completed")).toBeTruthy()
    const yourWeek = personalWeekSection()
    expect(
      within(yourWeek).getByRole("img", { name: "44% of assigned chores completed" }),
    ).toBeTruthy()
    expect(
      WEEK_SUMMARY_TEMPLATES.OVERDUE.some(
        ({ title, body }) =>
          within(yourWeek).queryByText(title) !== null ||
          within(yourWeek).queryByText(body) !== null,
      ),
    ).toBe(true)
    expect(within(yourWeek).getByText("Assigned").previousElementSibling?.textContent).toBe("9")
    expect(within(yourWeek).getByText("Completed").previousElementSibling?.textContent).toBe("4")
    expect(within(yourWeek).getByText("Due today").previousElementSibling?.textContent).toBe("1")
    expect(within(yourWeek).getByText("Overdue").previousElementSibling?.textContent).toBe("1")
  })

  it("shows completed personal chores in the subtle weekly progress bar", async () => {
    await startAtDashboard({
      weekSummary: { completedCount: 1, totalCount: 1, completionPercentage: 100 },
      today: [],
      thisWeek: [{ ...pendingAssignment, status: "COMPLETED", overdue: false }],
    })

    expect(screen.getByText("1 of 1 completed")).toBeTruthy()
    expect(screen.getByRole("img", { name: "100% of assigned chores completed" })).toBeTruthy()
  })

  it("keeps a prior-week Sunday overdue chore visible after the Monday rollover", async () => {
    vi.useFakeTimers({ toFake: ["Date"] })
    vi.setSystemTime(new Date("2026-10-19T12:00:00Z"))
    const sundayLaundry = {
      ...pendingAssignment,
      id: "sunday-laundry",
      title: "Laundry",
      categoryName: "Laundry",
      scheduledFor: "2026-10-18",
      dueAt: "2026-10-18T23:00:00Z",
      assignees: [{ userId: user.userId, displayName: user.displayName }],
      canComplete: true,
      overdue: true,
    }
    await startAtDashboard(
      {
        weekSummary: { completedCount: 0, totalCount: 0, completionPercentage: 0 },
        today: [],
        thisWeek: [],
        overdue: [sundayLaundry],
      },
      { ...household, timezone: "UTC" },
    )

    const yourWeek = personalWeekSection()
    expect(within(yourWeek).getByText("Assigned").previousElementSibling?.textContent).toBe("0")
    expect(within(yourWeek).getByText("Completed").previousElementSibling?.textContent).toBe("0")
    expect(within(yourWeek).getByText("Due today").previousElementSibling?.textContent).toBe("0")
    expect(within(yourWeek).getByText("Overdue").previousElementSibling?.textContent).toBe("1")
    expect(within(yourWeek).queryByRole("img")).toBeNull()
    expect(within(yourWeek).queryByText(/%/)).toBeNull()
    expect(
      WEEK_SUMMARY_TEMPLATES.OVERDUE.some(({ title, body }) => {
        return within(yourWeek).queryByText(title) || within(yourWeek).queryByText(body)
      }),
    ).toBe(true)

    const yours = screen.getByRole("region", { name: "Yours today" })
    expect(within(yours).getByRole("heading", { name: "Laundry" })).toBeTruthy()
    expect(within(yours).getByText("1 LEFT")).toBeTruthy()
    expect(within(yours).getByText(/^Overdue · was due /)).toBeTruthy()
    expect(
      within(screen.getByRole("region", { name: "Up next" })).queryByRole("heading", {
        name: "Laundry",
      }),
    ).toBeNull()
    expect(screen.getByText("0 of 0 chores completed")).toBeTruthy()

    fetchMock
      .mockResolvedValueOnce(jsonResponse({ token: "complete-csrf", headerName: "X-CSRF-TOKEN" }))
      .mockResolvedValueOnce(
        jsonResponse({ ...sundayLaundry, status: "COMPLETED", overdue: false }),
      )
      .mockResolvedValueOnce(
        jsonResponse({
          weekSummary: { completedCount: 0, totalCount: 0, completionPercentage: 0 },
          today: [],
          thisWeek: [],
          overdue: [],
        }),
      )
    fireEvent.click(screen.getByRole("button", { name: /^I did it/ }))
    await waitFor(() =>
      expect(
        within(screen.getByRole("region", { name: "Yours today" })).queryByRole("heading", {
          name: "Laundry",
        }),
      ).toBeNull(),
    )
    expect(
      within(personalWeekSection()).getByText("Overdue").previousElementSibling?.textContent,
    ).toBe("0")
    vi.useRealTimers()
  })

  it("orders actionable TODAY chores before completed chores", async () => {
    const completed = {
      ...pendingAssignment,
      id: "completed-washroom",
      title: "Clean Washroom",
      status: "COMPLETED" as const,
      canComplete: false,
      overdue: false,
      completedByDisplayName: "Jahid",
    }
    const overdue = {
      ...pendingAssignment,
      id: "overdue-laundry",
      title: "Laundry",
      status: "PENDING" as const,
      overdue: false,
    }
    await startAtDashboard({
      weekSummary: { completedCount: 1, totalCount: 2, completionPercentage: 50 },
      today: [completed, overdue],
      thisWeek: [completed, overdue],
      overdue: [],
    })

    const todayHeadings = within(screen.getByRole("region", { name: "Yours today" }))
      .getAllByRole("heading", { level: 3 })
      .map((heading) => heading.textContent)
    expect(todayHeadings).toEqual(["Laundry", "Clean Washroom"])
  })

  it("shows a no-assignment message without rendering meaningless progress", async () => {
    await startAtDashboard({
      weekSummary: { completedCount: 0, totalCount: 0, completionPercentage: 0 },
      today: [],
      thisWeek: [],
    })

    const yourWeek = personalWeekSection()
    expect(within(yourWeek).getByText("Assigned").previousElementSibling?.textContent).toBe("0")
    const completed = within(yourWeek).getByText("Completed").previousElementSibling
    const dueToday = within(yourWeek).getByText("Due today").previousElementSibling
    const overdue = within(yourWeek).getByText("Overdue").previousElementSibling
    expect(completed?.textContent).toBe("0")
    expect(dueToday?.textContent).toBe("0")
    expect(overdue?.textContent).toBe("0")
    expect(
      WEEK_SUMMARY_TEMPLATES.NO_ASSIGNMENTS.some(({ title, body }) => {
        return (
          within(yourWeek).queryByText(title) !== null ||
          within(yourWeek).queryByText(body) !== null
        )
      }),
    ).toBe(true)
    expect(within(yourWeek).queryByRole("img")).toBeNull()
    expect(within(yourWeek).queryByText(/%/)).toBeNull()
  })

  it("keeps chores shown in TODAY out of the future-only UP NEXT list", async () => {
    const todayKey = getLocalDateKey(new Date(), household.timezone)
    const tomorrowDate = new Date(`${todayKey}T12:00:00Z`)
    tomorrowDate.setUTCDate(tomorrowDate.getUTCDate() + 1)
    const tomorrowKey = tomorrowDate.toISOString().slice(0, 10)
    const todayAssignment = {
      ...pendingAssignment,
      id: "assignment-today",
      title: "Take out recycling",
      scheduledFor: `${todayKey}T18:00:00Z`,
      dueAt: `${todayKey}T18:00:00Z`,
      overdue: false,
    }
    const tomorrowAssignment = {
      ...pendingAssignment,
      id: "assignment-tomorrow",
      title: "Clean the hallway",
      scheduledFor: `${tomorrowKey}T18:00:00Z`,
      dueAt: `${tomorrowKey}T18:00:00Z`,
      overdue: false,
    }
    await startAtDashboard({
      weekSummary: { completedCount: 0, totalCount: 2, completionPercentage: 0 },
      today: [todayAssignment],
      thisWeek: [todayAssignment, tomorrowAssignment],
    })

    const today = screen.getByRole("region", { name: "Yours today" })
    const upNext = screen.getByRole("region", { name: "Up next" })
    expect(within(today).getByText("Take out recycling")).toBeTruthy()
    expect(within(upNext).getByText("Clean the hallway")).toBeTruthy()
    expect(within(upNext).queryByText("Take out recycling")).toBeNull()
    expect(within(upNext).getByText("Tomorrow")).toBeTruthy()
  })

  // Long: drives the whole flow in the rendered app; past 5 s on a loaded CI runner.
  it("signs out from Profile using the existing account flow", { timeout: 15_000 }, async () => {
    fetchMock.mockImplementation(async (input) => {
      const url = String(input)
      if (url.endsWith("/api/auth/me")) return jsonResponse(user)
      if (url.endsWith("/api/auth/providers"))
        return jsonResponse({ google: false, passwordReset: false })
      if (url.endsWith("/api/households")) return jsonResponse([household])
      if (url.endsWith("/api/households/home-1/dashboard")) return jsonResponse(dashboard)
      if (url.endsWith("/api/notifications/unread-count")) return jsonResponse({ count: 0 })
      if (url.endsWith("/api/profile")) {
        return jsonResponse({
          id: user.userId,
          displayName: user.displayName,
          email: user.email,
          avatarUrl: null,
          householdName: household.name,
          assigned: 5,
          completed: 2,
          completionRate: 40,
        })
      }
      if (url.endsWith("/api/auth/csrf")) {
        return jsonResponse({ token: "profile-logout-csrf", headerName: "X-CSRF-TOKEN" })
      }
      if (url.endsWith("/api/auth/logout")) return new Response(null, { status: 204 })
      return jsonResponse({}, 404)
    })

    render(<AppShell />)
    await screen.findByRole("heading", { name: "Yours today" }, { timeout: 3_000 })
    fireEvent.click(screen.getByRole("button", { name: "Profile" }))
    await screen.findByRole("heading", { name: user.displayName })
    expect(await screen.findByText(user.email)).toBeTruthy()
    const profileHeader = screen.getByRole("heading", { name: user.displayName }).closest("header")
    expect(profileHeader?.querySelector('button[aria-label^="Notifications"]')).toBeNull()
    expect(screen.getByRole("button", { name: "Edit profile" })).toBeTruthy()
    expect(screen.queryByText("Assigned")).toBeNull()
    expect(screen.queryByText("Completed")).toBeNull()
    expect(screen.queryByText("Rate")).toBeNull()
    expect(screen.queryByText("Rewards & streaks")).toBeNull()
    expect(screen.getByRole("button", { name: "Help & support" })).toBeTruthy()

    fireEvent.click(screen.getByRole("button", { name: "Edit profile" }))
    expect(await screen.findByRole("heading", { name: "Edit profile" })).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Back" }))
    expect(await screen.findByRole("heading", { name: user.displayName })).toBeTruthy()

    fireEvent.click(screen.getByRole("button", { name: "Appearance" }))
    expect(await screen.findByRole("heading", { name: "Appearance" })).toBeTruthy()
    expect(screen.getByRole("radio", { name: "Light" })).toBeTruthy()
    expect(screen.getByRole("radio", { name: "Dark" })).toBeTruthy()
    expect(screen.getByRole("radio", { name: "System" })).toBeTruthy()
    expect(screen.getByText("Use your device appearance")).toBeTruthy()
    expect(screen.queryByText("Always use the light theme.")).toBeNull()
    expect(screen.queryByText("Always use the dark theme.")).toBeNull()
    expect(
      screen.getByRole("radio", { name: "Light" }).closest("label")?.getAttribute("data-theme"),
    ).toBe("light")
    fireEvent.click(screen.getByRole("radio", { name: "Light" }))
    await waitFor(() => expect(document.documentElement.classList.contains("light")).toBe(true))
    fireEvent.click(screen.getByRole("radio", { name: "Dark" }))
    await waitFor(() => expect(document.documentElement.classList.contains("dark")).toBe(true))
    fireEvent.click(screen.getByRole("radio", { name: "System" }))
    await waitFor(() => expect(document.documentElement.classList.contains("light")).toBe(true))
    fireEvent.click(screen.getByRole("button", { name: "Back" }))
    expect(await screen.findByRole("heading", { name: user.displayName })).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Help & support" }))
    expect(await screen.findByRole("heading", { name: "Help & support" })).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Back" }))
    expect(await screen.findByRole("heading", { name: user.displayName })).toBeTruthy()

    const signOutButton = screen.getByRole("button", { name: "Sign out" })
    fireEvent.click(signOutButton)

    expect(await screen.findByRole("button", { name: "Sign in" })).toBeTruthy()
    expect(
      fetchMock.mock.calls.some(([url]) => url === "http://localhost:8080/api/auth/logout"),
    ).toBe(true)
  })

  it("loads upcoming and completed chores, shows server counts and refreshes after completion", async () => {
    await startAtDashboard({
      weekSummary: { completedCount: 0, totalCount: 0, completionPercentage: 0 },
      today: [],
      thisWeek: [],
    })
    // Shared with Ahmed, who is away that day: "I did it" completes at once (no "Who did it?").
    const shared = {
      ...pendingAssignment,
      assignees: [...pendingAssignment.assignees, { userId: "user-2", displayName: "Ahmed" }],
      awayAssigneeIds: ["user-2"],
    }
    fetchMock.mockResolvedValueOnce(jsonResponse([shared])).mockResolvedValueOnce(jsonResponse([]))
    fireEvent.click(screen.getByRole("button", { name: "My Chores" }))
    expect(await screen.findByRole("heading", { name: "My chores." })).toBeTruthy()
    expect(await screen.findByText("Clean Kitchen")).toBeTruthy()
    expect(screen.getByLabelText("Chore totals").textContent).toContain("1UPCOMING")
    expect(screen.getByLabelText("Chore totals").textContent).toContain("0DONE")
    expect(screen.getByText(/with Ahmed/)).toBeTruthy()

    const completed = {
      ...pendingAssignment,
      status: "COMPLETED",
      canComplete: false,
      overdue: false,
      completedByDisplayName: "Jahid",
    }
    let finishCompletion!: (response: Response) => void
    fetchMock
      .mockResolvedValueOnce(jsonResponse({ token: "my-chores-csrf", headerName: "X-CSRF-TOKEN" }))
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            finishCompletion = resolve
          }),
      )
      .mockResolvedValueOnce(jsonResponse([]))
      .mockResolvedValueOnce(jsonResponse([completed]))
    const completionButton = screen.getByRole("button", { name: /^I did it/ })
    fireEvent.click(completionButton)
    fireEvent.click(completionButton)

    await waitFor(() => expect(finishCompletion).toBeTypeOf("function"))
    expect(screen.getByLabelText("Chore totals").textContent).toContain("0UPCOMING")
    expect(screen.getByLabelText("Chore totals").textContent).toContain("1DONE")
    expect(
      fetchMock.mock.calls.filter(
        ([url, request]) =>
          url === "http://localhost:8080/api/households/home-1/assignments/assignment-1/complete" &&
          request?.method === "POST",
      ),
    ).toHaveLength(1)
    fireEvent.click(screen.getByRole("tab", { name: "Completed" }))
    expect(screen.getByText("Clean Kitchen")).toBeTruthy()
    expect(screen.getByText("Completing…")).toBeTruthy()

    finishCompletion(jsonResponse(completed))
    // The viewer did it: "Done <time> · Kitchen", never "Completed by <your own name>".
    await waitFor(() => expect(screen.getByText(/^Done.* · Kitchen$/)).toBeTruthy())
    expect(screen.queryByText(/Completed by/)).toBeNull()
    expect(
      fetchMock.mock.calls.some(
        ([url]) => url === "http://localhost:8080/api/households/home-1/my-chores?status=UPCOMING",
      ),
    ).toBe(true)
  })

  it("uses real member roles, join dates and progress in Household and Household Management", async () => {
    await startAtDashboard({
      weekSummary: { completedCount: 0, totalCount: 0, completionPercentage: 0 },
      today: [],
      thisWeek: [],
    })
    const members = [
      {
        userId: "user-1",
        displayName: "Jahid",
        role: "OWNER",
        joinedAt: "2026-01-15T12:00:00Z",
        assignedThisWeek: 4,
        completedThisWeek: 3,
      },
      {
        userId: "user-2",
        displayName: "Ahmed",
        role: "MEMBER",
        joinedAt: "2026-02-20T12:00:00Z",
        assignedThisWeek: 2,
        completedThisWeek: 1,
      },
    ]
    fetchMock.mockResolvedValueOnce(jsonResponse(members))
    fireEvent.click(screen.getByRole("button", { name: "Household" }))
    expect(await screen.findByText("Jahid")).toBeTruthy()
    expect(
      screen.getByRole("progressbar", {
        name: "75% of assigned chores completed this week",
      }),
    ).toBeTruthy()
    const currentMember = screen.getByRole("heading", { name: "Jahid" }).closest("article")!
    expect(within(currentMember).getByText("Owner")).toBeTruthy()
    expect(within(currentMember).getByText("Joined Jan 2026")).toBeTruthy()

    fetchMock
      .mockResolvedValueOnce(jsonResponse([]))
      .mockResolvedValueOnce(jsonResponse({ categories: [], activeMembers: [] }))
    fireEvent.click(screen.getByRole("button", { name: /Manage chores/ }))
    expect(await screen.findByRole("heading", { name: "Manage chores" })).toBeTruthy()
    expect(await screen.findByText("No shared chores yet.")).toBeTruthy()
    expect(screen.queryByRole("button", { name: /Members/ })).toBeNull()
  })

  it("lets an owner transfer ownership and leave in one atomic request", async () => {
    await startAtDashboard({
      weekSummary: { completedCount: 0, totalCount: 0, completionPercentage: 0 },
      today: [],
      thisWeek: [],
    })
    fetchMock.mockResolvedValueOnce(
      jsonResponse([
        {
          userId: user.userId,
          displayName: "Jahid",
          role: "OWNER",
          joinedAt: "2026-01-15T12:00:00Z",
          assignedThisWeek: 0,
          completedThisWeek: 0,
        },
        {
          userId: "user-2",
          displayName: "Ahmed",
          role: "ADMIN",
          joinedAt: "2026-02-20T12:00:00Z",
          assignedThisWeek: 0,
          completedThisWeek: 0,
        },
        {
          userId: "user-3",
          displayName: "Mina",
          role: "MEMBER",
          joinedAt: "2026-03-20T12:00:00Z",
          assignedThisWeek: 0,
          completedThisWeek: 0,
        },
        {
          userId: "user-4",
          displayName: "Invited user",
          role: "INVITED",
          joinedAt: "2026-03-20T12:00:00Z",
          assignedThisWeek: 0,
          completedThisWeek: 0,
        },
        {
          userId: "user-5",
          displayName: "Former member",
          role: "LEFT",
          joinedAt: "2026-03-20T12:00:00Z",
          assignedThisWeek: 0,
          completedThisWeek: 0,
        },
        {
          userId: "user-6",
          displayName: "Removed member",
          role: "REMOVED",
          joinedAt: "2026-03-20T12:00:00Z",
          assignedThisWeek: 0,
          completedThisWeek: 0,
        },
      ]),
    )
    fireEvent.click(screen.getByRole("button", { name: "Household" }))
    expect(await screen.findByText("Ahmed")).toBeTruthy()
    expect(screen.getByRole("button", { name: "Leave household" })).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Leave household" }))

    expect(screen.getByRole("heading", { name: "Pass the keys." })).toBeTruthy()
    expect(screen.getAllByRole("radio")).toHaveLength(2)
    fireEvent.click(screen.getByRole("radio", { name: /Ahmed/ }))
    fireEvent.click(screen.getByRole("button", { name: "Continue" }))
    expect(
      screen.getByRole("heading", { name: "Transfer ownership to Ahmed and leave?" }),
    ).toBeTruthy()
    expect(
      screen.getByText(/Ahmed becomes Owner\. You leave the household in the same action\./),
    ).toBeTruthy()

    fetchMock
      .mockResolvedValueOnce(
        jsonResponse({ token: "leave-owner-csrf", headerName: "X-CSRF-TOKEN" }),
      )
      .mockResolvedValueOnce(new Response(null, { status: 204 }))
      .mockResolvedValueOnce(jsonResponse([]))
    fireEvent.click(screen.getByRole("button", { name: "Transfer and leave" }))

    await screen.findByText("Welcome!")
    const leaveRequest = fetchMock.mock.calls.find(
      ([url, request]) =>
        url === "http://localhost:8080/api/households/home-1/leave" && request?.method === "POST",
    )
    expect(leaveRequest?.[1]?.body).toBe(JSON.stringify({ newOwnerUserId: "user-2" }))
    expect(
      fetchMock.mock.calls.filter(
        ([url]) => url === "http://localhost:8080/api/households/home-1/leave",
      ),
    ).toHaveLength(1)
  })

  it("offers the existing invite and delete household paths to a sole owner", async () => {
    await startAtDashboard({
      weekSummary: { completedCount: 0, totalCount: 0, completionPercentage: 0 },
      today: [],
      thisWeek: [],
    })
    fetchMock.mockResolvedValueOnce(
      jsonResponse([
        {
          userId: user.userId,
          displayName: "Jahid",
          role: "OWNER",
          joinedAt: "2026-01-15T12:00:00Z",
          assignedThisWeek: 0,
          completedThisWeek: 0,
        },
      ]),
    )
    fireEvent.click(screen.getByRole("button", { name: "Household" }))
    expect(await screen.findByText("Jahid")).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Leave household" }))

    expect(screen.getByText("You’re the only active member")).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Invite member" }))
    expect(screen.getByRole("dialog", { name: "Invite a housemate." })).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Close invite sheet" }))

    fireEvent.click(screen.getByRole("button", { name: "Leave household" }))
    expect(screen.getByRole("button", { name: "Household settings" })).toBeTruthy()
    fetchMock
      .mockResolvedValueOnce(
        jsonResponse({
          id: household.id,
          name: household.name,
          timezone: household.timezone,
          currentUserRole: "OWNER",
          createdAt: household.createdAt,
          description: null,
          notificationStyle: "NORMAL",
        }),
      )
      .mockResolvedValueOnce(jsonResponse([]))
    fireEvent.click(screen.getByRole("button", { name: "Household settings" }))
    expect(await screen.findByRole("heading", { name: "Household settings" })).toBeTruthy()
    expect(
      fetchMock.mock.calls.some(
        ([url]) => url === "http://localhost:8080/api/households/home-1/settings",
      ),
    ).toBe(true)
  })

  it.each(["MEMBER", "ADMIN"])(
    "%s retains the existing leave confirmation and leave request",
    async (role) => {
      const roleHousehold = { ...household, currentUserRole: role }
      await startAtDashboard(
        {
          weekSummary: { completedCount: 0, totalCount: 0, completionPercentage: 0 },
          today: [],
          thisWeek: [],
        },
        roleHousehold,
      )
      fetchMock.mockResolvedValueOnce(
        jsonResponse([
          {
            userId: user.userId,
            displayName: "Jahid",
            role,
            joinedAt: "2026-01-15T12:00:00Z",
            assignedThisWeek: 0,
            completedThisWeek: 0,
          },
        ]),
      )
      fireEvent.click(screen.getByRole("button", { name: "Household" }))
      expect(await screen.findByText("Jahid")).toBeTruthy()
      fireEvent.click(screen.getByRole("button", { name: "Leave household" }))
      expect(screen.getByRole("heading", { name: "Leave Apartment 305?" })).toBeTruthy()
      expect(
        within(screen.getByRole("dialog")).getByRole("button", { name: "Leave household" }),
      ).toBeTruthy()

      fetchMock
        .mockResolvedValueOnce(
          jsonResponse({ token: "member-leave-csrf", headerName: "X-CSRF-TOKEN" }),
        )
        .mockResolvedValueOnce(new Response(null, { status: 204 }))
        .mockResolvedValueOnce(jsonResponse([]))
      fireEvent.click(
        within(screen.getByRole("dialog")).getByRole("button", { name: "Leave household" }),
      )

      await screen.findByText("Welcome!")
      const leaveRequest = fetchMock.mock.calls.find(
        ([url, request]) =>
          url === "http://localhost:8080/api/households/home-1/leave" && request?.method === "POST",
      )
      expect(leaveRequest?.[1]?.body).toBeUndefined()
    },
  )

  it("keeps API failures distinct from empty dashboard and chore states", async () => {
    fetchMock
      .mockResolvedValueOnce(jsonResponse(user))
      .mockResolvedValueOnce(jsonResponse([household]))
      .mockRejectedValueOnce(new TypeError("offline"))
    render(<AppShell />)
    const alert = await screen.findByRole("alert", {}, { timeout: 3_000 })
    expect(alert.querySelector("h1")?.textContent).toBe("Something went wrong")
    expect(alert.querySelector("p")?.textContent).toBe(
      "Unable to connect to DirtyDuty. Please try again.",
    )
    expect(screen.queryByText("No chores due today!")).toBeNull()
  })

  it("does not offer completion when the server denies it and distinguishes My Chores errors from empty data", async () => {
    await startAtDashboard({
      weekSummary: { completedCount: 0, totalCount: 1, completionPercentage: 0 },
      today: [{ ...pendingAssignment, canComplete: false }],
      thisWeek: [],
    })
    const deniedChoreCard = screen
      .getByRole("heading", { name: "Clean Kitchen" })
      .closest("article")
    expect(deniedChoreCard).not.toBeNull()
    expect(within(deniedChoreCard!).queryByRole("button", { name: /^I did it/ })).toBeNull()
    fetchMock
      .mockRejectedValueOnce(new TypeError("offline"))
      .mockResolvedValueOnce(jsonResponse([]))
    fireEvent.click(screen.getByRole("button", { name: "My Chores" }))
    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      "Unable to connect to DirtyDuty. Please try again.",
    )
    expect(screen.queryByText("All caught up.")).toBeNull()
  })

  it("says Due today without a time when no due time is provided", async () => {
    const todayKey = getLocalDateKey(new Date(), household.timezone)
    const assignment = {
      ...pendingAssignment,
      scheduledFor: `${todayKey}T00:30:00Z`,
      dueAt: null,
      overdue: false,
    }
    await startAtDashboard({
      weekSummary: { completedCount: 0, totalCount: 1, completionPercentage: 0 },
      today: [assignment],
      thisWeek: [],
    })
    const assignmentCard = screen.getByRole("heading", { name: "Clean Kitchen" }).closest("article")
    expect(assignmentCard?.textContent).toContain("Due today")
    expect(assignmentCard?.textContent).not.toMatch(/\d{1,2}:\d{2}/)
  })

  it("uses the approved views with shared server data and synchronizes completions across screens", async () => {
    const assignments = [
      { ...pendingAssignment, overdue: false },
      {
        ...pendingAssignment,
        id: "assignment-2",
        choreId: "chore-2",
        title: "Sweep Living Room",
        categoryName: "Living Room",
        categoryIcon: "🪴",
        overdue: false,
      },
    ]
    const completedIds = new Set<string>()
    const createDashboard = (): HouseholdDashboard => {
      const currentAssignments = assignments.map((assignment) =>
        completedIds.has(assignment.id)
          ? {
              ...assignment,
              status: "COMPLETED" as const,
              canComplete: false,
              completedByDisplayName: user.displayName,
            }
          : assignment,
      )
      return {
        weekSummary: {
          completedCount: completedIds.size,
          totalCount: assignments.length,
          completionPercentage: Math.round((completedIds.size / assignments.length) * 100),
        },
        today: currentAssignments,
        thisWeek: currentAssignments,
        overdue: [],
      }
    }

    await startAtDashboard(createDashboard(), household)
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input)
      const method = init?.method ?? "GET"
      if (url.endsWith("/api/auth/csrf")) {
        return jsonResponse({ token: "redesign-csrf", headerName: "X-CSRF-TOKEN" })
      }
      if (url.endsWith(`/api/households/${household.id}/dashboard`)) {
        return jsonResponse(createDashboard())
      }
      if (url.endsWith(`/api/households/${household.id}/my-chores?status=UPCOMING`)) {
        return jsonResponse(
          assignments
            .filter((assignment) => !completedIds.has(assignment.id))
            .map((assignment) => ({ ...assignment, overdue: false })),
        )
      }
      if (url.endsWith(`/api/households/${household.id}/my-chores?status=COMPLETED`)) {
        return jsonResponse(
          assignments
            .filter((assignment) => completedIds.has(assignment.id))
            .map((assignment) => ({
              ...assignment,
              status: "COMPLETED",
              canComplete: false,
              overdue: false,
              completedByDisplayName: user.displayName,
            })),
        )
      }
      if (url.includes(`/api/households/${household.id}/assignments/`) && method === "POST") {
        const assignmentId = url.split("/").at(-2)
        const completedAssignment = assignments.find(({ id }) => id === assignmentId)
        if (!completedAssignment) return jsonResponse({ message: "Unknown assignment." }, 404)
        completedIds.add(completedAssignment.id)
        return jsonResponse({
          ...completedAssignment,
          status: "COMPLETED",
          canComplete: false,
          overdue: false,
          completedByDisplayName: user.displayName,
        })
      }
      if (url.endsWith("/api/notifications/preferences")) {
        return jsonResponse({ pushEnabled: false })
      }
      if (url.endsWith("/api/notifications/unread-count")) {
        return jsonResponse({ count: 0 })
      }
      return jsonResponse({}, 404)
    })

    expect(screen.getByRole("heading", { name: "Jahid." })).toBeTruthy()
    const homeCompleteButtons = screen.getAllByRole("button", { name: /^I did it/ })
    expect(homeCompleteButtons).toHaveLength(2)
    fireEvent.click(homeCompleteButtons[0])
    fireEvent.click(homeCompleteButtons[0])

    await waitFor(() => {
      expect(completedIds.has("assignment-1")).toBe(true)
      expect(screen.getByText("1 of 2 chores completed")).toBeTruthy()
    })
    expect(
      fetchMock.mock.calls.filter(
        ([url, request]) =>
          String(url).endsWith("/assignments/assignment-1/complete") && request?.method === "POST",
      ),
    ).toHaveLength(1)

    fireEvent.click(screen.getByRole("button", { name: "My Chores" }))
    expect(await screen.findByRole("heading", { name: "My chores." })).toBeTruthy()
    expect(await screen.findByText("Sweep Living Room")).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "I did it: Sweep Living Room" }))
    await waitFor(() => expect(completedIds.has("assignment-2")).toBe(true))
    fireEvent.click(screen.getByRole("tab", { name: "Completed" }))
    expect(await screen.findAllByText(/^Done /)).toHaveLength(2)

    fireEvent.click(screen.getByRole("button", { name: "Home" }))
    expect(await screen.findByText("2 of 2 chores completed")).toBeTruthy()
    expect(
      fetchMock.mock.calls.filter(
        ([url, request]) =>
          String(url).endsWith("/assignments/assignment-2/complete") && request?.method === "POST",
      ),
    ).toHaveLength(1)

    fireEvent.click(screen.getByRole("button", { name: "Household" }))
    expect(await screen.findByRole("button", { name: "Leave household" })).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Profile" }))
    await waitFor(() => expect(document.querySelector("[data-profile-redesign]")).not.toBeNull())
  })

  it("rolls back a failed completion in My Chores and exposes the error", async () => {
    await startAtDashboard(
      {
        weekSummary: { completedCount: 0, totalCount: 0, completionPercentage: 0 },
        today: [],
        thisWeek: [],
      },
      household,
    )
    const pending = { ...pendingAssignment, overdue: false }
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input)
      if (url.endsWith("/api/auth/csrf")) {
        return jsonResponse({ token: "rollback-csrf", headerName: "X-CSRF-TOKEN" })
      }
      if (url.endsWith(`/api/households/${household.id}/my-chores?status=UPCOMING`)) {
        return jsonResponse([pending])
      }
      if (url.endsWith(`/api/households/${household.id}/my-chores?status=COMPLETED`)) {
        return jsonResponse([])
      }
      if (
        url.endsWith(`/api/households/${household.id}/assignments/${pending.id}/complete`) &&
        init?.method === "POST"
      ) {
        return jsonResponse({ message: "Completion rejected." }, 500)
      }
      return jsonResponse({}, 404)
    })

    fireEvent.click(screen.getByRole("button", { name: "My Chores" }))
    expect(await screen.findByRole("heading", { name: "My chores." })).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "I did it: Clean Kitchen" }))

    expect(await screen.findByRole("alert")).toBeTruthy()
    await waitFor(() => {
      expect(screen.getByRole("button", { name: "I did it: Clean Kitchen" })).toBeTruthy()
      expect(screen.getByText("1")).toBeTruthy()
    })
    expect(
      fetchMock.mock.calls.filter(
        ([url, request]) =>
          String(url).endsWith(`/assignments/${pending.id}/complete`) && request?.method === "POST",
      ),
    ).toHaveLength(1)
  })
})
