// @vitest-environment jsdom

import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { AppShell } from "./app-shell"
import { clearCsrfToken } from "@/lib/auth/api"
import type { AssignmentDTO, HouseholdDashboard } from "@/lib/household/chores"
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
const allActions = {
  canMove: true,
  canSkip: true,
  canUnskip: false,
  canReassign: true,
  moveEarliest: today,
  moveLatest: null,
  maxAssignees: 1,
}

function chore(overrides: Partial<AssignmentDTO> = {}): AssignmentDTO {
  return {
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
    originalDate: null,
    moved: false,
    reassigned: false,
    actions: allActions,
    ...overrides,
  }
}

function json(payload: unknown, status = 200) {
  return new Response(JSON.stringify(payload), {
    status,
    headers: { "content-type": "application/json" },
  })
}

type Server = {
  dashboard: HouseholdDashboard
  upcoming: AssignmentDTO[]
  action?: (url: string, init?: RequestInit) => Promise<Response>
  /** Later dashboard and My Chores answers, for refreshes after an action. */
  after?: () => Pick<Server, "dashboard" | "upcoming">
}

function serve(server: Server) {
  fetchMock.mockImplementation(async (input, init) => {
    const url = String(input)
    if (url.endsWith("/api/auth/me")) return json(user)
    if (url.endsWith("/api/auth/csrf")) return json({ token: "t", headerName: "X-CSRF-TOKEN" })
    if (url.endsWith("/api/households")) return json([household])
    if (url.endsWith("/dashboard")) return json((server.after?.() ?? server).dashboard)
    if (url.includes("/my-chores?status=UPCOMING")) {
      return json((server.after?.() ?? server).upcoming)
    }
    if (url.includes("/my-chores?status=COMPLETED")) return json([])
    if (url.endsWith("/chore-management-options")) {
      return json({
        categories: [],
        activeMembers: [
          { userId: "owner", displayName: "Olive" },
          { userId: "ben", displayName: "Ben" },
          { userId: "cara", displayName: "Cara" },
        ],
      })
    }
    if (url.endsWith("/chores/chore-garbage")) {
      return json({
        id: "chore-garbage",
        schedule: {
          kind: "AS_NEEDED",
          recurrenceRule: null,
          participantUserIds: ["ben", "owner"],
        },
      })
    }
    if (
      /\/assignments\/[^/]+\/(move|skip|unskip|assignees|flag|complete)$/.test(url) &&
      server.action
    ) {
      return server.action(url, init)
    }
    if (url.endsWith("/api/notifications/preferences")) return json({ pushEnabled: false })
    if (url.endsWith("/api/notifications/unread-count")) return json({ count: 0 })
    return json({}, 404)
  })
}

function dashboardWith(items: AssignmentDTO[], completed = 0): HouseholdDashboard {
  return {
    weekSummary: {
      completedCount: completed,
      totalCount: items.filter((item) => item.status !== "SKIPPED").length,
      completionPercentage: 0,
    },
    today: items.filter((item) => item.scheduledFor === today),
    thisWeek: items,
    overdue: [],
  }
}

function deferred() {
  let resolve!: (response: Response) => void
  const promise = new Promise<Response>((done) => {
    resolve = done
  })
  return { promise, resolve }
}

async function startAtHome() {
  render(<AppShell initialScreen="dashboard" />)
  await screen.findByRole("heading", { name: "Yours today" }, { timeout: 3_000 })
}

const twoDaysAgo = new Date(Date.now() - 2 * 86_400_000).toISOString()

function job(overrides: Partial<AssignmentDTO> = {}): AssignmentDTO {
  return chore({
    id: "garbage",
    choreId: "chore-garbage",
    title: "Garbage",
    categoryName: "Bins",
    kind: "AS_NEEDED",
    dueAt: `${today}T23:30:00Z`,
    assignees: [{ userId: "ben", displayName: "Ben" }],
    turn: { userId: "ben", displayName: "Ben" },
    lastDone: { at: twoDaysAgo, byUserId: "abu", byDisplayName: "Abubakar" },
    flag: null,
    repeat: { intervalCount: null, intervalUnit: null, backstopDays: 2, dueTime: "23:30" },
    canComplete: false,
    actions: { ...allActions, canMove: false, canSkip: false, canReassign: false, canFlag: true },
    ...overrides,
  })
}

describe("household jobs (When needed) on Home and My Chores", () => {
  beforeEach(() => {
    fetchMock.mockReset()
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

  it("collapses the household jobs on Home and opens a job in the I did it / Remind sheet", async () => {
    serve({ dashboard: { ...dashboardWith([]), householdJobs: [job()] }, upcoming: [] })
    await startAtHome()

    const section = await screen.findByRole("region", { name: "Household jobs" })
    fireEvent.click(
      within(section).getByRole("button", { name: "Household jobs, 1 waiting · Garbage (Ben)" }),
    )
    fireEvent.click(within(section).getByRole("button", { name: /^Garbage, Ben's turn/ }))

    const sheet = screen.getByRole("dialog", { name: "Garbage" })
    expect(within(sheet).getByText("Ben's turn")).toBeTruthy()
    expect(within(sheet).getByText("Last done 2 days ago by Abubakar")).toBeTruthy()
    expect(within(sheet).getByRole("button", { name: "Remind Ben" })).toBeTruthy()
    // Not in the rotation: nothing to do but remind.
    expect(within(sheet).queryByRole("button", { name: "I did it" })).toBeNull()
  })
  it("hides the section when the household has no When needed chores", async () => {
    serve({ dashboard: dashboardWith([]), upcoming: [] })
    await startAtHome()
    expect(screen.queryByRole("region", { name: "Household jobs" })).toBeNull()
  })

  it("shows Reminder sent at once, and Already asked then the server's flag after a 409", async () => {
    vi.useFakeTimers({ toFake: ["Date"] })
    vi.setSystemTime(new Date(`${today}T15:00:00Z`))
    const response = deferred()
    const calls: string[] = []
    let conflicted = false
    const benAsked = job({
      flag: { at: `${today}T14:59:00Z`, byUserId: "ben", byDisplayName: "Ben" },
    })
    serve({
      dashboard: { ...dashboardWith([]), householdJobs: [job()] },
      upcoming: [],
      action: (url) => {
        calls.push(url)
        return response.promise
      },
      after: () => ({
        dashboard: { ...dashboardWith([]), householdJobs: [conflicted ? benAsked : job()] },
        upcoming: [],
      }),
    })
    await startAtHome()

    const section = await screen.findByRole("region", { name: "Household jobs" })
    fireEvent.click(within(section).getByRole("button", { name: /waiting · Garbage/ }))
    fireEvent.click(within(section).getByRole("button", { name: /^Garbage, Ben's turn/ }))
    const sheet = screen.getByRole("dialog", { name: "Garbage" })
    fireEvent.click(within(sheet).getByRole("button", { name: "Remind Ben" }))
    expect(
      (within(sheet).getByRole("button", { name: "Reminder sent" }) as HTMLButtonElement).disabled,
    ).toBe(true)
    await waitFor(() => expect(calls.at(-1)).toMatch(/\/assignments\/garbage\/flag$/))

    conflicted = true
    response.resolve(json({ message: "Already flagged at 2:59 PM." }, 409))
    expect(await within(sheet).findByText("Already asked at 2:59 PM.")).toBeTruthy()
    expect(
      await within(sheet).findByText("You can remind again at 4:59 PM.", {}, { timeout: 3_000 }),
    ).toBeTruthy()
  })
  it("lets a participant whose turn it is not do the job with I did it from My Chores", async () => {
    const theirTurn = job({ canComplete: true })
    const completed = { ...theirTurn, status: "COMPLETED" as const, canComplete: false }
    const calls: string[] = []
    serve({
      dashboard: dashboardWith([]),
      upcoming: [theirTurn],
      action: async (url) => {
        calls.push(url)
        return json(completed)
      },
    })
    await startAtHome()
    fireEvent.click(screen.getAllByRole("button", { name: /My chores/i })[0])

    const section = await screen.findByRole("region", { name: "Household jobs" })
    expect(within(section).getByText("Ben's turn")).toBeTruthy()
    fireEvent.click(within(section).getByRole("button", { name: "I did it Garbage" }))
    await waitFor(() => expect(calls.at(-1)).toMatch(/\/assignments\/garbage\/complete$/))
  })

  it("puts a flagged job first with a full-width I did it and no reminder button on the viewer's turn", async () => {
    const mine = job({
      id: "mine",
      title: "Recycling",
      turn: { userId: "owner", displayName: "Olive" },
      assignees: [{ userId: "owner", displayName: "Olive" }],
      canComplete: true,
      lastDone: null,
      flag: {
        at: new Date(Date.now() - 10 * 60_000).toISOString(),
        byUserId: "ben",
        byDisplayName: "Ben",
      },
    })
    serve({ dashboard: dashboardWith([]), upcoming: [job({ canComplete: true }), mine] })
    await startAtHome()
    fireEvent.click(screen.getAllByRole("button", { name: /My chores/i })[0])

    const section = await screen.findByRole("region", { name: "Household jobs" })
    const cards = within(section).getAllByRole("article")
    expect(cards[0].getAttribute("aria-label")).toBe("Recycling")
    expect(within(cards[0]).getByText("Your turn")).toBeTruthy()
    expect(within(cards[0]).getByText("Not done yet")).toBeTruthy()
    expect(within(cards[0]).getByText("Ben asked 10 min ago")).toBeTruthy()
    expect(within(cards[0]).getByRole("button", { name: "I did it Recycling" })).toBeTruthy()
    expect(
      within(cards[0]).queryByRole("button", {
        name: /^(Needs doing|Reminder sent|Remind again):/,
      }),
    ).toBeNull()
  })
  it("puts the Needs doing confirmation under the job card, then holds Reminder sent", async () => {
    vi.useFakeTimers({ toFake: ["Date"] })
    vi.setSystemTime(new Date(`${today}T15:00:00Z`))
    let flagged: AssignmentDTO | null = null
    serve({
      dashboard: dashboardWith([]),
      upcoming: [job()],
      action: async () => {
        flagged = job({
          flag: { at: new Date().toISOString(), byUserId: "owner", byDisplayName: "Olive" },
        })
        return json(flagged)
      },
      after: () => ({ dashboard: dashboardWith([]), upcoming: [flagged ?? job()] }),
    })
    await startAtHome()
    fireEvent.click(screen.getAllByRole("button", { name: /My chores/i })[0])

    fireEvent.click(await screen.findByRole("button", { name: "Needs doing: Garbage" }))
    const confirmation = await screen.findByRole("status")
    expect(confirmation.textContent).toBe("Flagged. Ben has been told.")
    expect(confirmation.previousElementSibling?.getAttribute("aria-label")).toBe("Garbage")

    const card = screen.getByRole("article", { name: "Garbage" })
    expect(within(card).getByText("You asked just now")).toBeTruthy()
    expect(
      within(card)
        .getByRole("button", { name: "Reminder sent: Garbage" })
        .getAttribute("aria-disabled"),
    ).toBe("true")
    expect(within(card).getByText("You can remind again at 5:00 PM")).toBeTruthy()
  })
  it("shows Already done next to the job's new open copy after someone else did it", async () => {
    let done = false
    const fresh = job({ id: "garbage-next", turn: { userId: "owner", displayName: "Olive" } })
    serve({
      dashboard: dashboardWith([]),
      upcoming: [job({ canComplete: true })],
      action: async () => {
        done = true
        return json({ message: "Already done by Ben." }, 409)
      },
      after: () => ({
        dashboard: dashboardWith([]),
        upcoming: [done ? fresh : job({ canComplete: true })],
      }),
    })
    await startAtHome()
    fireEvent.click(screen.getAllByRole("button", { name: /My chores/i })[0])
    const section = await screen.findByRole("region", { name: "Household jobs" })
    fireEvent.click(within(section).getByRole("button", { name: "I did it Garbage" }))

    const alert = await screen.findByRole("alert")
    expect(alert.textContent).toBe("Already done by Ben.")
    await waitFor(() =>
      expect(document.querySelector('[data-household-job="garbage-next"]')).toBeTruthy(),
    )
    expect(
      document.querySelector('[data-household-job="garbage-next"]')?.nextElementSibling
        ?.textContent,
    ).toBe("Already done by Ben.")
  })

  it("shows an occurrence action error under its card on Home and My Chores", async () => {
    const pending = chore()
    serve({
      dashboard: dashboardWith([pending]),
      upcoming: [pending],
      action: async () => json({ message: "This chore is already scheduled on that day." }, 400),
    })
    await startAtHome()

    fireEvent.click(
      await screen.findByRole("button", { name: "More actions for Kitchen clean-up" }),
    )
    const dialog = screen.getByRole("dialog", { name: "Kitchen clean-up" })
    fireEvent.click(within(dialog).getByRole("button", { name: "Skip this day" }))
    fireEvent.click(within(dialog).getAllByRole("button", { name: "Skip this day" }).at(-1)!)
    const alert = await screen.findByRole("alert")
    expect(alert.textContent).toBe("This chore is already scheduled on that day.")
    expect(alert.previousElementSibling?.getAttribute("data-occurrence-card")).toBe("kitchen")

    fireEvent.click(screen.getAllByRole("button", { name: /My chores/i })[0])
    fireEvent.click(
      await screen.findByRole("button", { name: "More actions for Kitchen clean-up" }),
    )
    const sheet = screen.getByRole("dialog", { name: "Kitchen clean-up" })
    fireEvent.click(within(sheet).getByRole("button", { name: "Skip this day" }))
    fireEvent.click(within(sheet).getAllByRole("button", { name: "Skip this day" }).at(-1)!)
    await waitFor(() =>
      expect(
        document.querySelector('[data-occurrence-card="kitchen"]')?.nextElementSibling?.textContent,
      ).toBe("This chore is already scheduled on that day."),
    )
  })

  it("offers only the rotation, in rotation order, when reassigning a When needed chore", async () => {
    const owned = job({
      canComplete: true,
      actions: { ...allActions, canMove: false, canSkip: false, canReassign: true, canFlag: true },
    })
    serve({ dashboard: dashboardWith([]), upcoming: [owned] })
    await startAtHome()
    fireEvent.click(screen.getAllByRole("button", { name: /My chores/i })[0])

    fireEvent.click(await screen.findByRole("button", { name: "More actions for Garbage" }))
    const dialog = screen.getByRole("dialog", { name: "Garbage" })
    fireEvent.click(within(dialog).getByRole("button", { name: /Reassign/ }))
    const group = await within(dialog).findByRole("radiogroup", { name: "Rotation members" })
    expect(
      within(group)
        .getAllByRole("radio")
        .map((option) => option.textContent?.trim()),
    ).toEqual(["Ben", "Olive"])
    expect(within(dialog).queryByText("Cara")).toBeNull()
  })

  it("keeps the household member list for reassigning other chores", async () => {
    const pending = chore()
    serve({ dashboard: dashboardWith([pending]), upcoming: [pending] })
    await startAtHome()
    fireEvent.click(
      await screen.findByRole("button", { name: "More actions for Kitchen clean-up" }),
    )
    const dialog = screen.getByRole("dialog", { name: "Kitchen clean-up" })
    fireEvent.click(within(dialog).getByRole("button", { name: /Reassign/ }))
    const group = await within(dialog).findByRole("radiogroup", { name: "Household members" })
    expect(within(group).getAllByRole("radio")).toHaveLength(3)
  })
  it("shows a failed I did it once, under the card in Yours today", async () => {
    const flaggedMine = job({
      assignees: [{ userId: "owner", displayName: "Olive" }],
      canComplete: true,
      overdue: true,
    })
    serve({
      dashboard: { ...dashboardWith([]), overdue: [flaggedMine], householdJobs: [flaggedMine] },
      upcoming: [],
      action: async () => json({ message: "Already done by Ben." }, 409),
    })
    await startAtHome()

    const yours = screen.getByRole("region", { name: "Yours today" })
    fireEvent.click(within(yours).getByRole("button", { name: "I did it" }))
    await screen.findByText("Already done by Ben.", {}, { timeout: 3_000 })
    expect(screen.getAllByText("Already done by Ben.")).toHaveLength(1)
    const restored = screen.getByRole("region", { name: "Yours today" })
    expect(within(restored).getByText("Already done by Ben.")).toBeTruthy()
  })

  it("keeps a job done when its response is lost but a refresh shows it in jobsDoneToday", async () => {
    const mine = job({
      assignees: [{ userId: "owner", displayName: "Olive" }],
      turn: { userId: "owner", displayName: "Olive" },
      canComplete: true,
    })
    const kitchen = chore()
    const lost = deferred()
    let refreshed = false
    serve({
      dashboard: { ...dashboardWith([kitchen]), householdJobs: [mine] },
      upcoming: [],
      action: async (url) => {
        if (url.includes("/garbage/")) return lost.promise
        refreshed = true
        return json({ ...kitchen, status: "COMPLETED", canComplete: false })
      },
      after: () =>
        refreshed
          ? {
              upcoming: [],
              dashboard: {
                ...dashboardWith([{ ...kitchen, status: "COMPLETED", canComplete: false }]),
                householdJobs: [],
                // The server did record it: now only in the viewer's jobs done today.
                jobsDoneToday: [
                  {
                    ...mine,
                    status: "COMPLETED",
                    canComplete: false,
                    completedAt: new Date().toISOString(),
                    completedByDisplayName: "Olive",
                    actions: { ...mine.actions!, canUndo: true },
                  },
                ],
              },
            }
          : { dashboard: { ...dashboardWith([kitchen]), householdJobs: [mine] }, upcoming: [] },
    })
    // After the refresh that shows it done, later refreshes fail, so nothing hides a roll back.
    const served = fetchMock.getMockImplementation()!
    let confirmingLoads = 0
    fetchMock.mockImplementation(async (input, init) => {
      if (String(input).endsWith("/dashboard") && refreshed && ++confirmingLoads > 1) {
        return json({ message: "Try again." }, 500)
      }
      return served(input, init)
    })
    await startAtHome()

    const yours = screen.getByRole("region", { name: "Yours today" })
    const [garbageDone, kitchenDone] = within(yours).getAllByRole("button", { name: "I did it" })
    fireEvent.click(garbageDone)
    fireEvent.click(kitchenDone)
    await waitFor(() => expect(refreshed).toBe(true))
    await screen.findByRole("button", { name: "Undo Garbage" }, { timeout: 3_000 })
    // The lost response fails, but the refresh already confirmed it: no roll back.
    await act(async () => {
      lost.resolve(json({ message: "Network went away." }, 503))
      await new Promise((settle) => setTimeout(settle, 100))
    })
    const after = screen.getByRole("region", { name: "Yours today" })
    expect(within(after).getByRole("button", { name: "Undo Garbage" })).toBeTruthy()
    expect(within(after).queryByRole("button", { name: "I did it" })).toBeNull()
  })

  it("turns Reminder sent into Remind again when the 2-hour window ends, with the sheet open", async () => {
    // A controlled clock: the window ends ten minutes from now, whatever the machine's speed.
    vi.useFakeTimers({ toFake: ["Date", "setTimeout", "clearTimeout"], shouldAdvanceTime: true })
    const now = new Date(`${today}T15:00:00Z`).getTime()
    vi.setSystemTime(now)
    const remindedAt = new Date(now - 2 * 60 * 60 * 1000 + 10 * 60 * 1000).toISOString()
    serve({
      dashboard: {
        ...dashboardWith([]),
        householdJobs: [
          job({ flag: { at: remindedAt, byUserId: "owner", byDisplayName: "Olive" } }),
        ],
      },
      upcoming: [],
    })
    await startAtHome()

    const section = await screen.findByRole("region", { name: "Household jobs" })
    fireEvent.click(within(section).getByRole("button", { name: /waiting · Garbage/ }))
    fireEvent.click(within(section).getByRole("button", { name: /^Garbage, Ben's turn/ }))
    const sheet = screen.getByRole("dialog", { name: "Garbage" })
    expect(
      (within(sheet).getByRole("button", { name: "Reminder sent" }) as HTMLButtonElement).disabled,
    ).toBe(true)
    expect(within(sheet).getByText("You can remind again at 3:10 PM.")).toBeTruthy()
    expect(within(sheet).queryByRole("button", { name: "Remind again" })).toBeNull()

    // No tap, no refresh: once the window ends the button comes back.
    await act(async () => {
      vi.advanceTimersByTime(10 * 60 * 1000 + 1_000)
    })
    const again = within(sheet).getByRole("button", { name: "Remind again" })
    expect((again as HTMLButtonElement).disabled).toBe(false)
    expect(within(sheet).queryByRole("button", { name: "Reminder sent" })).toBeNull()
  })

  it("gives a second completion's Undo toast its own six seconds", async () => {
    const kitchen = chore()
    const bath = chore({ id: "bath", choreId: "chore-bath", title: "Bathroom" })
    const done = new Map<string, AssignmentDTO>()
    const completed = (item: AssignmentDTO): AssignmentDTO => ({
      ...item,
      status: "COMPLETED",
      canComplete: false,
      completedAt: new Date().toISOString(),
      completedByDisplayName: "Olive",
      actions: { ...allActions, canUndo: true },
    })
    const state = () => [kitchen, bath].map((item) => done.get(item.id) ?? item)
    serve({
      dashboard: dashboardWith([kitchen, bath]),
      upcoming: [],
      action: async (url) => {
        const item = url.includes("/bath/") ? bath : kitchen
        done.set(item.id, completed(item))
        return json(done.get(item.id))
      },
      after: () => ({ dashboard: dashboardWith(state()), upcoming: [] }),
    })
    await startAtHome()
    vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout"], shouldAdvanceTime: true })

    const yours = screen.getByRole("region", { name: "Yours today" })
    fireEvent.click(within(yours).getAllByRole("button", { name: "I did it" })[0])
    await screen.findByText("Marked done")
    await act(async () => {
      vi.advanceTimersByTime(4_000)
    })
    fireEvent.click(
      within(screen.getByRole("region", { name: "Yours today" })).getByRole("button", {
        name: "I did it",
      }),
    )
    await waitFor(() =>
      expect(
        within(screen.getByRole("region", { name: "Yours today" })).queryByRole("button", {
          name: "I did it",
        }),
      ).toBeNull(),
    )
    // Past the first toast's six seconds, the second one is still up.
    await act(async () => {
      vi.advanceTimersByTime(3_000)
    })
    expect(screen.getByText("Marked done")).toBeTruthy()
    await act(async () => {
      vi.advanceTimersByTime(3_500)
    })
    expect(screen.queryByText("Marked done")).toBeNull()
  })
})
