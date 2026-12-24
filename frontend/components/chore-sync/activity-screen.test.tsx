// @vitest-environment jsdom

import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { activityApi, type ActivityEvent, type ActivityPage } from "@/lib/activity/api"
import { ApiError } from "@/lib/auth/api"
import { ChoreSyncProvider, useChoreSync } from "@/lib/chore-sync/store"
import { ActivityScreen } from "./screens/activity-screen"
import { ChoreHistoryScreen } from "./screens/chore-history-screen"

const household = vi.hoisted(() => ({ refresh: vi.fn() }))
vi.mock("@/lib/household/household-context", async (importOriginal) => {
  const home = { id: "home", name: "1501", timezone: "America/Halifax" }
  return {
    ...(await importOriginal<typeof import("@/lib/household/household-context")>()),
    useHouseholds: () => ({
      activeHousehold: home,
      households: [home],
      refresh: household.refresh,
    }),
  }
})

const farhan = { userId: "f", name: "Farhan", key: "f" }

function event(id: string, title: string, extra: Partial<ActivityEvent> = {}): ActivityEvent {
  return {
    id,
    type: "CHORE_COMPLETED",
    category: "DONE",
    occurredAt: "2026-12-24T15:00:00Z",
    actor: farhan,
    choreId: `chore-${title}`,
    title,
    subject: null,
    day: null,
    dueAt: null,
    assignees: [],
    creditedTo: [],
    coveredFor: null,
    turns: null,
    lastDay: null,
    reason: null,
    cause: null,
    requestType: null,
    requestedBy: null,
    asked: null,
    swapTitle: null,
    swapDay: null,
    listTitle: null,
    postType: null,
    allFuture: false,
    awayNotice: false,
    backfilled: false,
    changes: [],
    ...extra,
  }
}

const pageOf = (rows: ActivityEvent[][], nextCursor: string | null = null): ActivityPage => ({
  rows: rows.map((events) => ({ id: events[0].id, events })),
  nextCursor,
  chore: null,
})

function Shown() {
  const { screen: current, navigate } = useChoreSync()
  if (current === "activity") return <ActivityScreen />
  if (current === "chore-history") return <ChoreHistoryScreen />
  return <button onClick={() => navigate("activity")}>On {current}</button>
}

const open = () =>
  render(
    <ChoreSyncProvider initialScreen="activity">
      <Shown />
    </ChoreSyncProvider>,
  )

const click = (name: string | RegExp) => fireEvent.click(screen.getByRole("button", { name }))
const pick = (role: "checkbox" | "radio", name: RegExp) =>
  fireEvent.click(screen.getByRole(role, { name }))
const type = (text: string) =>
  fireEvent.change(screen.getByRole("searchbox"), { target: { value: text } })

describe("the Activity screen", () => {
  const page = vi.spyOn(activityApi, "page")
  const people = vi.spyOn(activityApi, "people")
  const history = vi.spyOn(activityApi, "choreHistory")

  beforeEach(() => {
    vi.useFakeTimers({ toFake: ["Date"], now: new Date("2026-12-24T16:00:00Z") })
    page.mockReset().mockResolvedValue(pageOf([[event("a", "Bins")]]))
    history.mockReset().mockResolvedValue({
      ...pageOf([[event("a", "Bins")]]),
      chore: {
        id: "chore-Bins",
        title: "Bins",
        archived: true,
        kind: "CALENDAR",
        recurrenceRule: "FREQ=DAILY",
        startsOn: null,
        endsOn: null,
        intervalCount: null,
        intervalUnit: null,
        backstopDays: null,
      },
    })
    people.mockReset().mockResolvedValue({
      people: [
        { key: "f", userId: "f", name: "Farhan", role: "OWNER", kind: "MEMBER" },
        { key: "DIRTYDUTY", userId: null, name: "DirtyDuty", role: null, kind: "DIRTYDUTY" },
      ],
    })
    household.refresh.mockReset().mockResolvedValue([])
    window.history.replaceState(null, "", "/")
  })

  afterEach(() => {
    cleanup()
    vi.useRealTimers()
  })

  it("filters by person, type and date, and clears them", async () => {
    open()
    await screen.findByRole("button", { name: /^Farhan completed Bins/ })

    click("Person")
    await screen.findByRole("checkbox", { name: /DirtyDuty/ })
    pick("checkbox", /DirtyDuty/)
    click("Show activity")
    click("Type")
    pick("checkbox", /^Board/)
    pick("checkbox", /^Done/)
    click("Show activity")
    click("Date")
    pick("radio", /Last 7 days/)
    click("Show activity")

    await waitFor(() =>
      expect(page).toHaveBeenLastCalledWith(
        "home",
        {
          search: "",
          people: ["DIRTYDUTY"],
          categories: ["DONE", "BOARD"],
          from: "2026-12-18",
          to: "2026-12-24",
        },
        undefined,
      ),
    )
    expect(screen.getByRole("button", { name: "Person: DirtyDuty" })).toBeTruthy()
    expect(screen.getByRole("button", { name: "Type: 2 types" })).toBeTruthy()
    expect(await screen.findByText("1 result")).toBeTruthy()

    page.mockResolvedValue(pageOf([]))
    click("Clear date filter")
    expect(await screen.findByText("No activity matches these filters.")).toBeTruthy()
    click("Clear filters")
    expect(screen.getByRole("button", { name: "Person" })).toBeTruthy()
  })

  it("picks a range of dates, in either order", async () => {
    open()
    await screen.findByRole("button", { name: /^Farhan completed Bins/ })
    click("Date")
    pick("radio", /Choose dates/)
    expect(screen.getByRole("button", { name: "Friday, December 25" })).toHaveProperty(
      "disabled",
      true,
    )
    click("Friday, December 18")
    click("Thursday, December 10")
    expect(screen.getByText("Dec 10 to Dec 18. You can go back 12 months.")).toBeTruthy()
    click("Show activity")
    expect(await screen.findByRole("button", { name: "Date: Dec 10 to 18" })).toBeTruthy()
  })

  it("searches once typing pauses, and ignores a late answer to an older search", async () => {
    open()
    await screen.findByRole("button", { name: /^Farhan completed Bins/ })
    const answers = new Map<string, (page: ActivityPage) => void>()
    page.mockImplementation(
      (_, { search }) => new Promise((resolve) => void answers.set(search, resolve)),
    )
    type("b")
    type("bi")
    expect(page).toHaveBeenCalledTimes(1)
    await waitFor(() => expect([...answers.keys()]).toEqual(["bi"]))
    type("milk")
    await waitFor(() => expect(answers.has("milk")).toBe(true))

    await act(async () => answers.get("milk")!(pageOf([[event("m", "Milk")]])))
    await act(async () => answers.get("bi")!(pageOf([[event("b", "Bins")]])))
    expect(screen.getByRole("button", { name: /^Farhan completed Milk/ })).toBeTruthy()
    expect(screen.queryByRole("button", { name: /^Farhan completed Bins/ })).toBeNull()
  })

  it("opens a group, newest first", async () => {
    page.mockResolvedValue(pageOf([[event("2", "Mop"), event("1", "Dust")]]))
    open()
    await screen.findByRole("button", { name: /^Farhan completed 2 chores/ })
    expect(screen.queryByText("Mop")).toBeNull()
    click("Show all 2")
    const items = within(screen.getByText("Mop").closest("ul")!).getAllByRole("listitem")
    expect(items.map((item) => item.textContent)).toEqual(["Mop", "Dust"])
    click("Show less")
    expect(screen.queryByText("Mop")).toBeNull()
  })

  it("closes when the server refuses a later page: the person's role changed", async () => {
    let reachEnd = () => {}
    vi.stubGlobal(
      "IntersectionObserver",
      class {
        constructor(callback: (entries: { isIntersecting: boolean }[]) => void) {
          reachEnd = () => callback([{ isIntersecting: true }])
        }
        observe() {}
        disconnect() {}
      },
    )
    page.mockResolvedValue(pageOf([[event("a", "Bins")]], "next"))
    open()
    await screen.findByRole("button", { name: /^Farhan completed Bins/ })
    // A refresh from just before is still on its way.
    let lateRefresh: (page: ActivityPage) => void = () => {}
    page.mockReturnValueOnce(new Promise((resolve) => (lateRefresh = resolve)))
    fireEvent.focus(window)
    page.mockRejectedValue(new ApiError("No", 403, "forbidden"))
    await act(async () => reachEnd())
    await act(async () => lateRefresh(pageOf([[event("a", "Bins")]])))
    vi.unstubAllGlobals()

    expect(screen.getByText("Only owners and admins can see this")).toBeTruthy()
    expect(screen.queryByRole("button", { name: /Bins/ })).toBeNull()
    expect(screen.queryByRole("searchbox")).toBeNull()
    expect(household.refresh).toHaveBeenCalledOnce()
    click("Back to Household")
    expect(screen.getByText("On household")).toBeTruthy()
  })

  it("keeps its search through a chore's history, and drops it once left", async () => {
    open()
    type("bins")
    await screen.findByText("1 result")
    click(/^Farhan completed Bins/)
    // Typed just before leaving, not searched yet.
    type("bins and")
    click("See this chore’s history")
    expect(await screen.findByText("Archived")).toBeTruthy()
    expect(await screen.findByRole("button", { name: /^Farhan completed it/ })).toBeTruthy()
    expect(history).toHaveBeenCalledWith("home", "chore-Bins", undefined)

    click("Back")
    // Shown at once, from what was loaded.
    expect(screen.getByText("1 result")).toBeTruthy()
    expect(screen.getByRole("searchbox")).toHaveProperty("value", "bins and")

    click("Back")
    click("On household")
    expect(screen.getByRole("searchbox")).toHaveProperty("value", "")
    await screen.findByRole("button", { name: /^Farhan completed Bins/ })
  })
})
