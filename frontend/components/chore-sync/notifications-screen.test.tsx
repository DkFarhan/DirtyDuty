// @vitest-environment jsdom

import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react"
import { ApiError } from "@/lib/auth/api"
import { ChoreSyncProvider, useChoreSync } from "@/lib/chore-sync/store"
import { notificationResource, useDataSync } from "@/lib/data-sync/data-sync-context"
import type { Notification, NotificationPage, WaitingRequest } from "@/lib/notifications/api"
import { notificationApi } from "@/lib/notifications/api"
import { mergeFirstPage } from "@/lib/merge-first-page"
import { NotificationsScreen } from "./screens/notifications-screen"

const household = vi.hoisted(() => ({ select: vi.fn() }))
vi.mock("@/lib/household/household-context", async (importOriginal) => ({
  ...(await importOriginal<typeof import("@/lib/household/household-context")>()),
  useOptionalHouseholds: () => ({
    activeHousehold: { timezone: "America/Halifax" },
    selectHousehold: household.select,
  }),
}))

const READ_AT = "2026-12-24T16:00:00.123456Z"

function note(id: string, sentAt: string, extra: Partial<Notification> = {}): Notification {
  return {
    id,
    type: "CHORE_DUE_SOON",
    category: "CHORE_REMINDER",
    priority: "NORMAL",
    title: `Title ${id}`,
    message: `Message ${id}`,
    referenceType: null,
    referenceId: null,
    status: "SENT",
    scheduledAt: null,
    sentAt,
    deliveredAt: sentAt,
    readAt: null,
    createdAt: sentAt,
    ...extra,
  }
}

function request(id: string): WaitingRequest {
  return {
    id,
    householdId: "house-1",
    title: `${id} asks for a hand`,
    message: "Can you take Bins (tomorrow)?",
    createdAt: "2026-12-24T12:00:00Z",
  }
}

function pageOf(items: Notification[], extra: Partial<NotificationPage> = {}): NotificationPage {
  return {
    items,
    nextCursor: null,
    readUpTo: "cutoff",
    newCount: items.filter((item) => !item.readAt).length,
    waiting: [],
    ...extra,
  }
}

function Shown() {
  const { screen: current } = useChoreSync()
  const { revision } = useDataSync(notificationResource)
  return (
    <>
      <output data-testid="counts">{revision}</output>
      {current === "notifications" ? <NotificationsScreen /> : <p>On {current}</p>}
    </>
  )
}

/** How many times the counts on Home and Profile were told to load again. */
const countsRefreshed = () => Number(screen.getByTestId("counts").textContent)

function open() {
  return render(
    <ChoreSyncProvider initialScreen="notifications">
      <Shown />
    </ChoreSyncProvider>,
  )
}

const comeBack = () => act(async () => void window.dispatchEvent(new Event("focus")))
const row = (id: string) => screen.findByRole("button", { name: new RegExp(`Title ${id}\\.`) })

describe("notifications", () => {
  const page = vi.spyOn(notificationApi, "page")
  const readUpTo = vi.spyOn(notificationApi, "readUpTo")
  const target = vi.spyOn(notificationApi, "target")
  let reachEnd: () => void

  beforeEach(() => {
    vi.useFakeTimers({ toFake: ["Date"], now: new Date("2026-12-24T16:00:00Z") })
    page.mockReset().mockResolvedValue(pageOf([]))
    readUpTo.mockReset().mockResolvedValue({ readAt: READ_AT })
    target.mockReset().mockResolvedValue({ available: true })
    household.select.mockReset()
    vi.stubGlobal(
      "IntersectionObserver",
      class {
        constructor(callback: (entries: Array<{ isIntersecting: boolean }>) => void) {
          reachEnd = () => callback([{ isIntersecting: true }])
        }
        observe() {}
        disconnect() {}
      },
    )
    window.history.replaceState(null, "", "/")
  })

  afterEach(() => {
    cleanup()
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  it("groups by day in the household's zone, with a time or a date", async () => {
    page.mockResolvedValue(
      pageOf([
        note("a", "2026-12-24T04:00:00Z"), // midnight in Halifax
        note("b", "2026-12-24T03:59:00Z"),
        note("c", "2026-12-23T04:00:00Z"),
        note("d", "2026-12-21T12:00:00Z", { readAt: "2026-12-22T00:00:00Z" }),
        note("e", "2025-12-30T12:00:00Z"),
      ]),
    )
    open()
    const groupRows = async (name: string) =>
      within(await screen.findByRole("region", { name }))
        .getAllByRole("button")
        .map((button) => button.textContent)
    expect(await groupRows("Today")).toEqual(["New. Title a. Message a. 12:00 AM, Today."])
    expect(await groupRows("Yesterday")).toEqual([
      "New. Title b. Message b. 11:59 PM, Yesterday.",
      "New. Title c. Message c. 12:00 AM, Yesterday.",
    ])
    expect(await groupRows("Earlier")).toEqual([
      "Title d. Message d. Dec 21.",
      "New. Title e. Message e. Dec 30, 2025.",
    ])
    expect(screen.getByText("Notifications are deleted after 30 days.")).toBeTruthy()
  })

  it("reads what it loaded and clears the counts, but keeps the dots, also on older pages", async () => {
    page.mockResolvedValueOnce(
      pageOf([note("a", "2026-12-24T12:00:00Z")], { nextCursor: "next", newCount: 2 }),
    )
    open()
    const before = countsRefreshed()
    expect(await row("a")).toHaveProperty("textContent", expect.stringMatching(/^New\./))
    await waitFor(() => expect(countsRefreshed()).toBe(before + 1))
    expect(readUpTo).toHaveBeenCalledExactlyOnceWith("cutoff")
    expect(screen.getByText("2 new")).toBeTruthy()

    page.mockResolvedValueOnce(
      pageOf([
        note("b", "2026-12-20T12:00:00Z", { readAt: READ_AT }),
        note("c", "2026-12-19T12:00:00Z", { readAt: "2026-12-19T13:00:00Z" }),
      ]),
    )
    await act(async () => reachEnd())
    expect(page).toHaveBeenLastCalledWith("next")
    expect((await row("b")).textContent).toMatch(/^New\./)
    expect((await row("c")).textContent).toMatch(/^Title/)
  })

  it("keeps the counts when marking read fails, and tries again on coming back", async () => {
    page.mockResolvedValue(pageOf([note("a", "2026-12-24T12:00:00Z")]))
    readUpTo.mockRejectedValueOnce(new ApiError("Offline.", null, "network"))
    open()
    const before = countsRefreshed()
    await row("a")
    await waitFor(() => expect(readUpTo).toHaveBeenCalledOnce())
    expect(countsRefreshed()).toBe(before)
    expect(screen.queryByRole("alert")).toBeNull()

    await comeBack()
    await waitFor(() => expect(countsRefreshed()).toBe(before + 1))
    expect(screen.getByText("1 new")).toBeTruthy()
  })

  it("counts one that arrived once, also when marking it read fails first", async () => {
    const a = note("a", "2026-12-24T12:00:00Z")
    page.mockResolvedValueOnce(pageOf([a]))
    open()
    await waitFor(() => expect(readUpTo).toHaveBeenCalledOnce())
    page.mockResolvedValue(
      pageOf([note("b", "2026-12-24T13:00:00Z"), { ...a, readAt: READ_AT }], { newCount: 1 }),
    )
    readUpTo.mockRejectedValueOnce(new ApiError("Offline.", null, "network"))
    await comeBack()
    await waitFor(() => expect(readUpTo).toHaveBeenCalledTimes(2))
    await comeBack()
    await waitFor(() => expect(readUpTo).toHaveBeenCalledTimes(3))
    expect(screen.getByText("2 new")).toBeTruthy()
  })

  it("shows one that was delivered again only at the top", () => {
    const [a, b, c] = ["a", "b", "c"].map((id) => note(id, "2026-12-24T12:00:00Z"))
    const merged = mergeFirstPage(
      { items: [a, b, c], nextCursor: null },
      { items: [c, a], nextCursor: "next" },
    )
    expect(merged.items.map((item) => item.id)).toEqual([c.id, a.id, b.id])
  })

  it("refreshes in the foreground: new ones on top, older pages kept", async () => {
    const a = note("a", "2026-12-24T12:00:00Z")
    page.mockResolvedValueOnce(pageOf([a], { nextCursor: "next" }))
    open()
    await row("a")
    page.mockResolvedValueOnce(pageOf([note("b", "2026-12-20T12:00:00Z")]))
    await act(async () => reachEnd())
    await row("b")

    page.mockResolvedValueOnce(
      pageOf([note("z", "2026-12-24T15:00:00Z"), { ...a, readAt: READ_AT }], {
        nextCursor: "other",
      }),
    )
    await comeBack()
    await row("z")
    expect(screen.getByText("2 new")).toBeTruthy()
    expect((await row("a")).textContent).toMatch(/^New\./)
    expect(await row("b")).toBeTruthy()
    // The end was already loaded, so there is nothing more to fetch.
    expect(screen.getByText("Notifications are deleted after 30 days.")).toBeTruthy()
  })

  it("shows two requests, then all, and leaves the empty card as Nothing else new", async () => {
    page.mockResolvedValue(
      pageOf([], { waiting: ["Ana", "Ben", "Cy", "Di"].map(request), readUpTo: "cutoff" }),
    )
    open()
    const waiting = await screen.findByRole("region", { name: "Waiting for you" })
    expect(within(waiting).getAllByRole("article")).toHaveLength(2)
    expect(screen.getByText("4 requests waiting")).toBeTruthy()
    expect(screen.getByText("Nothing else new")).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Show all 4 requests" }))
    expect(within(waiting).getAllByRole("article")).toHaveLength(4)

    // Older notifications below don't change what is waiting.
    page.mockResolvedValue(
      pageOf([note("old", "2026-12-20T12:00:00Z", { readAt: "2026-12-21T00:00:00Z" })], {
        waiting: ["Cy"].map(request),
      }),
    )
    await comeBack()
    expect(await screen.findByText("1 request waiting")).toBeTruthy()

    fireEvent.click(screen.getByRole("button", { name: /^Open request: Cy/ }))
    expect(await screen.findByText("On dashboard")).toBeTruthy()
    expect(household.select).toHaveBeenCalledWith("house-1")
  })

  it("says so when a waiting request was answered meanwhile", async () => {
    page.mockResolvedValueOnce(pageOf([], { waiting: [request("Ana")] }))
    open()
    fireEvent.click(await screen.findByRole("button", { name: /^Open request/ }))
    expect(await screen.findByText("This request was already answered or closed.")).toBeTruthy()
    expect(screen.queryByText("Waiting for you")).toBeNull()
    expect(screen.getByText("Nothing new")).toBeTruthy()
  })

  it.each([
    ["BOARD_POST_NEW", "BOARD_POST", "This post was deleted.", "board-post"],
    ["BOARD_LIST_NEEDED_TODAY", "BOARD_LIST", "This list was removed.", "board"],
    [
      "REQUEST_UNCLAIMED",
      "CHORE_REQUEST",
      "This request was already answered or closed.",
      "dashboard",
    ],
    [
      "CHORE_ASSIGNED",
      "CHORE_ASSIGNMENT",
      "This chore isn’t on the schedule anymore.",
      "my-chores",
    ],
  ])(
    "%s says when its target is gone, and opens it when it isn't",
    async (type, referenceType, gone, opens) => {
      page.mockResolvedValue(
        pageOf([note("a", "2026-12-24T12:00:00Z", { type, referenceType, referenceId: "ref-1" })]),
      )
      target.mockResolvedValueOnce({ available: false })
      open()
      fireEvent.click(await row("a"))
      expect(await screen.findByText(gone)).toBeTruthy()
      fireEvent.click(await row("a"))
      expect(await screen.findByText(`On ${opens}`)).toBeTruthy()
    },
  )

  it.each([
    ["HOUSEHOLD_JOINED", "household", "household"],
    ["THANKS_RECEIVED", "thanks", "progress"],
    ["PROGRESS_WEEKLY_RECAP", "progress", "progress"],
    ["SOMETHING_NEW", "household", "household"],
  ])("%s shows its icon and opens its screen", async (type, icon, opens) => {
    page.mockResolvedValue(pageOf([note("a", "2026-12-24T12:00:00Z", { type })]))
    open()
    const button = await row("a")
    expect(button.querySelector(`[data-category="${icon}"]`)).toBeTruthy()
    fireEvent.click(button)
    expect(await screen.findByText(`On ${opens}`)).toBeTruthy()
    expect(target).not.toHaveBeenCalled()
  })

  it("offers to try again when the list, or an older page, doesn't load", async () => {
    page.mockRejectedValueOnce(new TypeError("offline"))
    open()
    expect(await screen.findByText("Couldn’t load notifications")).toBeTruthy()
    page.mockResolvedValueOnce(pageOf([note("a", "2026-12-24T12:00:00Z")], { nextCursor: "next" }))
    fireEvent.click(screen.getByRole("button", { name: "Try again" }))
    await row("a")

    page.mockRejectedValueOnce(new TypeError("offline"))
    await act(async () => reachEnd())
    expect(await screen.findByText("Couldn’t load older notifications.")).toBeTruthy()
    page.mockResolvedValueOnce(pageOf([note("b", "2026-12-20T12:00:00Z")]))
    fireEvent.click(screen.getByRole("button", { name: "Try again" }))
    expect(await row("b")).toBeTruthy()
  })

  it("opens Preferences from the gear", async () => {
    open()
    expect(await screen.findByText("You’re all caught up")).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Notification preferences" }))
    expect(screen.getByText("On notification-preferences")).toBeTruthy()
  })
})
