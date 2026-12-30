// @vitest-environment jsdom

import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { ApiError } from "@/lib/auth/api"
import type { BoardList, BoardListItem } from "@/lib/board/api"

const api = vi.hoisted(() => ({
  lists: vi.fn(),
  items: vi.fn(),
  recentNames: vi.fn(),
  add: vi.fn(),
  update: vi.fn(),
  buy: vi.fn(),
  unbuy: vi.fn(),
  claim: vi.fn(),
  remove: vi.fn(),
  create: vi.fn(),
  rename: vi.fn(),
  archive: vi.fn(),
}))
vi.mock("@/lib/board/api", () => ({ boardListApi: api }))

import { GIVE_UP_MS } from "@/lib/use-foreground-refresh"
import { BoardListsView } from "./board-lists-view"
import {
  ANSWER_MS,
  ITEMS_REFRESH_MS,
  LISTS_REFRESH_MS,
  UNDO_MS,
  useBoardLists,
} from "./use-board-lists"

/** What the server has now; the calls below answer with a copy of it. */
let server: { lists: { id: string; name: string }[]; items: BoardListItem[] }

function item(name: string, overrides: Partial<BoardListItem> = {}): BoardListItem {
  return {
    id: name.toLowerCase(),
    listId: "shopping",
    name,
    note: null,
    addedByUserId: "sam",
    addedByDisplayName: "Sam",
    claimedByUserId: null,
    claimedByDisplayName: null,
    neededToday: false,
    neededTodayByDisplayName: null,
    boughtAt: null,
    boughtByUserId: null,
    boughtByDisplayName: null,
    createdAt: "2026-11-21T10:00:00Z",
    ...overrides,
  }
}
const listNow = (id: string): BoardList => ({
  id,
  name: server.lists.find((list) => list.id === id)!.name,
  defaultList: id === "shopping",
  openCount: server.items.filter((one) => one.listId === id && !one.boughtAt).length,
  todayCount: 0,
  createdAt: "2026-11-01T00:00:00Z",
})
const listsNow = () => ({ lists: server.lists.map(({ id }) => listNow(id)), toBuyCount: 0 })
const itemsNow = (id: string) => {
  if (!server.lists.some((list) => list.id === id)) {
    throw new ApiError("This list is no longer on the board.", 404, "validation")
  }
  const mine = server.items.filter((one) => one.listId === id)
  return {
    list: listNow(id),
    items: mine.filter((one) => !one.boughtAt),
    boughtToday: mine.filter((one) => one.boughtAt),
  }
}

/** A promise that the test answers when it wants to. */
function later<T>() {
  let answer: (value: T) => void = () => undefined
  const promise = new Promise<T>((resolve) => (answer = resolve))
  return { promise, answer: (value: T) => act(async () => answer(value)) }
}

function Lists({ householdId = "home" }: { householdId?: string }) {
  const state = useBoardLists(householdId, {
    viewerId: "me",
    active: true,
    requestedListId: null,
    onChanged: () => undefined,
  })
  return <BoardListsView state={state} theme="dark" viewerId="me" />
}

const wait = (ms: number) => act(async () => void (await vi.advanceTimersByTimeAsync(ms)))
const names = () =>
  [...document.querySelectorAll("[data-list-item]")].map((row) =>
    row.getAttribute("data-list-item"),
  )
const button = (name: string | RegExp) => screen.getByRole("button", { name })
const click = (name: string | RegExp) => act(async () => void fireEvent.click(button(name)))
const field = () => screen.getByRole<HTMLInputElement>("textbox", { name: /^Add to/ })

let visibility = "visible"
async function setVisibility(value: "visible" | "hidden") {
  visibility = value
  await act(async () => {
    document.dispatchEvent(new Event("visibilitychange"))
    if (value === "visible") window.dispatchEvent(new Event("focus"))
  })
}

describe("Lists that update by themselves", () => {
  beforeEach(async () => {
    vi.useFakeTimers()
    window.localStorage.clear()
    visibility = "visible"
    vi.spyOn(document, "visibilityState", "get").mockImplementation(
      () => visibility as DocumentVisibilityState,
    )
    server = { lists: [{ id: "shopping", name: "Shopping" }], items: [item("Eggs")] }
    Object.values(api).forEach((mock) => mock.mockReset())
    api.recentNames.mockResolvedValue([])
    api.lists.mockImplementation(async () => listsNow())
    api.items.mockImplementation(async (_home: string, id: string) => itemsNow(id))
  })
  afterEach(() => {
    cleanup()
    vi.useRealTimers()
    vi.restoreAllMocks()
  })
  const open = async () => {
    render(<Lists />)
    await wait(0)
    expect(names()).toEqual(["eggs"])
  }

  it("shows what others do: items about every 10 seconds, lists about every 30", async () => {
    await open()
    fireEvent.change(field(), { target: { value: "bre" } })
    field().focus()
    const before = document.querySelector('[data-list-item="eggs"]')
    server.items.push(item("Milk"))
    server.lists.push({ id: "party", name: "Party" })
    await wait(ITEMS_REFRESH_MS)
    expect(names()).toEqual(["eggs", "milk"])
    expect(button(/^Shopping\s?2$/)).toBeTruthy()
    expect(api.lists).toHaveBeenCalledTimes(1)
    // What the reader does stays as it is.
    expect(field().value).toBe("bre")
    expect(document.activeElement).toBe(field())
    expect(document.querySelector('[data-list-item="eggs"]')).toBe(before)

    await wait(LISTS_REFRESH_MS - ITEMS_REFRESH_MS)
    expect(api.lists).toHaveBeenCalledTimes(2)
    expect(button(/^Party\s?0$/)).toBeTruthy()
  })

  it("sends nothing in the background, and asks once when the app comes back", async () => {
    await open()
    await setVisibility("hidden")
    await wait(10 * ITEMS_REFRESH_MS)
    expect(api.items).toHaveBeenCalledTimes(1)
    server.items.push(item("Milk"))
    await setVisibility("visible")
    await act(async () => void window.dispatchEvent(new Event("online")))
    expect(names()).toEqual(["eggs", "milk"])
    expect(api.items).toHaveBeenCalledTimes(2)
    expect(api.lists).toHaveBeenCalledTimes(2)
  })

  it("sends nothing while offline", async () => {
    await open()
    const online = vi.spyOn(navigator, "onLine", "get").mockReturnValue(false)
    await act(async () => void window.dispatchEvent(new Event("offline")))
    await wait(10 * ITEMS_REFRESH_MS)
    expect(api.items).toHaveBeenCalledTimes(1)
    online.mockReturnValue(true)
    await act(async () => void window.dispatchEvent(new Event("online")))
    expect(api.items).toHaveBeenCalledTimes(2)
  })

  it("waits longer after each failure, up to 2 minutes, and shows nothing of it", async () => {
    await open()
    api.items.mockRejectedValue(new ApiError("Down", 500, "server"))
    const calls = () => api.items.mock.calls.length - 1
    for (const [ms, expected] of [
      [10_000, 1],
      [19_000, 1],
      [1_000, 2],
      [39_000, 2],
      [1_000, 3],
      [80_000, 4],
      [119_000, 4],
      [1_000, 5],
      [120_000, 6],
    ]) {
      await wait(ms)
      expect(calls()).toBe(expected)
    }
    expect(names()).toEqual(["eggs"])
    expect(screen.queryByRole("alert")).toBeNull()
  })

  it.each([
    [401, "unauthenticated"],
    [403, "forbidden"],
  ] as const)("doesn't repeat after a %i", async (status, kind) => {
    await open()
    api.items.mockRejectedValue(new ApiError("No", status, kind))
    await wait(100 * ITEMS_REFRESH_MS)
    expect(api.items).toHaveBeenCalledTimes(2)
  })

  it("drops an answer older than my own change, and asks again after it", async () => {
    await open()
    // Asked before I add milk, answered while that is on its way.
    const old = later<unknown>()
    const before = itemsNow("shopping")
    api.items.mockReturnValueOnce(old.promise)
    await wait(ITEMS_REFRESH_MS)
    const added = later<unknown>()
    api.add.mockReturnValueOnce(added.promise)
    fireEvent.change(field(), { target: { value: "Milk" } })
    await act(async () => void fireEvent.submit(field().closest("form")!))
    await old.answer(before)
    expect(api.items).toHaveBeenCalledTimes(2)
    server.items.push(item("Milk"))
    await added.answer({ item: item("Milk"), existing: false })
    expect(names()).toEqual(["eggs", "milk"])
    expect(api.items).toHaveBeenCalledTimes(3)

    // Asked before I buy eggs, answered after that is done.
    const older = later<unknown>()
    const earlier = itemsNow("shopping")
    api.items.mockReturnValueOnce(older.promise)
    await wait(ITEMS_REFRESH_MS)
    api.buy.mockImplementation(async () => {
      server.items[0] = item("Eggs", { boughtAt: "2026-11-21T12:00:00Z" })
      return server.items[0]
    })
    await click("Mark bought: Eggs")
    await older.answer(earlier)
    expect(names()).toEqual(["milk"])
    expect(api.items).toHaveBeenCalledTimes(5)
  })

  it("ends a refresh that takes too long before it asks again", async () => {
    await open()
    api.items.mockReturnValueOnce(new Promise(() => undefined))
    await wait(ITEMS_REFRESH_MS)
    const signal = api.items.mock.lastCall![2] as AbortSignal
    expect(signal.aborted).toBe(false)
    await wait(GIVE_UP_MS)
    expect(signal.aborted).toBe(true)
    expect(api.items).toHaveBeenCalledTimes(2)
    server.items.push(item("Milk"))
    await wait(2 * ITEMS_REFRESH_MS)
    expect(names()).toEqual(["eggs", "milk"])
  })

  it("updates by itself although the first load never ends", async () => {
    api.items.mockReturnValueOnce(new Promise(() => undefined))
    render(<Lists />)
    await wait(0)
    await wait(GIVE_UP_MS - 1000)
    expect(api.items).toHaveBeenCalledTimes(1)
    await wait(1000 + ITEMS_REFRESH_MS)
    expect(names()).toEqual(["eggs"])
  })

  it.each([
    ["in order", [[0], [1]]],
    ["the other way round", [[1], [0]]],
    ["together", [[0, 1]]],
    ["together, the other way round", [[1, 0]]],
  ])("counts an item once when I add it twice in a row, answered %s", async (_, turns) => {
    await open()
    const answers = [later<unknown>(), later<unknown>()]
    for (const { promise } of answers) {
      api.add.mockReturnValueOnce(promise)
      fireEvent.change(field(), { target: { value: "Milk" } })
      await act(async () => void fireEvent.submit(field().closest("form")!))
    }
    for (const turn of turns) {
      await act(async () => {
        for (const index of turn) {
          void answers[index].answer({ item: item("Milk"), existing: index === 1 })
        }
      })
    }
    expect(names()).toEqual(["eggs", "milk"])
    expect(button(/^Shopping\s?2$/)).toBeTruthy()
  })

  it("doesn't count an item again that I add before the items are there", async () => {
    api.items.mockReturnValue(new Promise(() => undefined))
    render(<Lists />)
    await wait(0)
    api.add.mockResolvedValue({ item: item("Eggs"), existing: true })
    fireEvent.change(field(), { target: { value: "Eggs" } })
    await act(async () => void fireEvent.submit(field().closest("form")!))
    expect(api.add).toHaveBeenCalledTimes(1)
    expect(button(/^Shopping\s?1$/)).toBeTruthy()
  })

  it("doesn't ask while my change is on its way", async () => {
    await open()
    const claimed = later<unknown>()
    api.claim.mockReturnValueOnce(claimed.promise)
    await click("I'll get it: Eggs")
    await wait(ANSWER_MS - 1)
    expect(api.items).toHaveBeenCalledTimes(1)
    server.items[0] = item("Eggs", { claimedByUserId: "me", claimedByDisplayName: "Me" })
    await claimed.answer(server.items[0])
    expect(screen.getByText("You're getting it")).toBeTruthy()
    expect(api.items).toHaveBeenCalledTimes(2)
  })

  it("asks the server after 15 seconds without an answer, and puts back what it doesn't have", async () => {
    await open()
    const added = later<unknown>()
    api.add.mockReturnValueOnce(added.promise)
    fireEvent.change(field(), { target: { value: "Milk" } })
    await act(async () => void fireEvent.submit(field().closest("form")!))
    server.items.push(item("Bread"))
    await wait(ANSWER_MS - 1)
    expect(api.items).toHaveBeenCalledTimes(1)
    expect(field().value).toBe("")
    await wait(1)
    expect(names()).toEqual(["eggs", "bread"])
    expect(screen.getByRole("alert").textContent).toBe("That didn't go through. Please try again.")
    expect(field().value).toBe("Milk")

    // It arrives after all: the next refresh shows it, and the answer to it, later still, nothing.
    server.items.push(item("Milk"))
    await wait(ITEMS_REFRESH_MS)
    expect(names()).toEqual(["eggs", "bread", "milk"])
    server.items = server.items.filter((one) => one.id !== "milk")
    await wait(ITEMS_REFRESH_MS)
    await added.answer({ item: item("Milk"), existing: false })
    expect(names()).toEqual(["eggs", "bread"])
    expect(button(/^Shopping\s?2$/)).toBeTruthy()
  })

  it("says nothing when the server has the change whose answer is lost", async () => {
    await open()
    api.add.mockImplementationOnce(() => {
      server.items.push(item("Milk"))
      return later().promise
    })
    fireEvent.change(field(), { target: { value: " milk " } })
    await act(async () => void fireEvent.submit(field().closest("form")!))
    await wait(ANSWER_MS)
    expect(names()).toEqual(["eggs", "milk"])
    expect(button(/^Shopping\s?2$/)).toBeTruthy()
    expect(screen.queryByRole("alert")).toBeNull()
    expect(field().value).toBe("")
  })

  it("takes a purchase back that never reached the server, also when nothing answers", async () => {
    await open()
    api.buy.mockReturnValue(later().promise)
    await click("Mark bought: Eggs")
    expect(names()).toEqual([])
    await wait(ANSWER_MS)
    expect(names()).toEqual(["eggs"])
    expect(button(/^Shopping\s?1$/)).toBeTruthy()
    expect(screen.getByRole("alert")).toBeTruthy()

    await click("Mark bought: Eggs")
    api.items.mockReturnValue(later().promise)
    await wait(ANSWER_MS)
    expect(names()).toEqual([])
    await wait(ANSWER_MS)
    expect(names()).toEqual(["eggs"])
    expect(button(/^Shopping\s?1$/)).toBeTruthy()
    // And it goes on by itself.
    api.items.mockImplementation(async (_home: string, id: string) => itemsNow(id))
    server.items.push(item("Milk"))
    await wait(GIVE_UP_MS)
    expect(names()).toEqual(["eggs", "milk"])
  })

  it("keeps what I type meanwhile, and leaves a list I have gone to alone", async () => {
    server.lists.push({ id: "party", name: "Party" })
    server.items.push(item("Cups", { listId: "party" }))
    await open()
    api.add.mockReturnValue(later().promise)
    fireEvent.change(field(), { target: { value: "Milk" } })
    await act(async () => void fireEvent.submit(field().closest("form")!))
    fireEvent.change(field(), { target: { value: "Bre" } })
    await wait(ANSWER_MS)
    expect(field().value).toBe("Bre")

    await act(async () => void fireEvent.submit(field().closest("form")!))
    await click(/^Party/)
    await wait(ANSWER_MS)
    expect(names()).toEqual(["cups"])
    expect(field().value).toBe("")
  })

  it("puts the count of a list I left back when its purchase never arrived", async () => {
    server.lists.push({ id: "party", name: "Party" })
    await open()
    api.buy.mockReturnValue(later().promise)
    await click("Mark bought: Eggs")
    expect(button(/^Shopping\s?0$/)).toBeTruthy()
    await click(/^Party/)
    await wait(ANSWER_MS)
    expect(button(/^Shopping\s?1$/)).toBeTruthy()
    expect(button(/^Party/).getAttribute("aria-pressed")).toBe("true")
  })

  it("says so when I didn't get to take an item over, or to delete one bought meanwhile", async () => {
    server.items = [item("Eggs", { claimedByUserId: "sam", claimedByDisplayName: "Sam" })]
    await open()
    const failure = "That didn't go through. Please try again."
    api.claim.mockReturnValue(later().promise)
    await click("More actions for Eggs")
    await click(/^I'll get it instead/)
    await wait(ANSWER_MS)
    expect(screen.getByRole("alert").textContent).toBe(failure)

    api.remove.mockReturnValue(later().promise)
    await click("More actions for Eggs")
    await click("Delete")
    expect(screen.queryByRole("alert")).toBeNull()
    server.items = [item("Eggs", { boughtAt: "2026-11-21T10:05:00Z", boughtByUserId: "sam" })]
    await wait(ANSWER_MS)
    expect(screen.getByRole("alert").textContent).toBe(failure)
  })

  it("asks for the lists when a new list has no answer", async () => {
    await open()
    const create = async () => {
      await click("List")
      fireEvent.change(screen.getByLabelText("Name"), { target: { value: "Party" } })
      await click("Create list")
      await wait(ANSWER_MS)
    }
    api.create.mockReturnValue(later().promise)
    await create()
    expect(screen.getByRole("alert").textContent).toBe("That didn't go through. Please try again.")
    expect(screen.getByLabelText<HTMLInputElement>("Name").value).toBe("Party")
    // This time only the answer gets lost.
    await click("Create list")
    server.lists.push({ id: "party", name: "Party" })
    await wait(ANSWER_MS)
    expect(button(/^Party\s?0$/).getAttribute("aria-pressed")).toBe("true")
    expect(screen.getAllByRole("button", { name: /^Party/ })).toHaveLength(1)
  })

  it("keeps a list I made, renamed or archived over an older answer about the lists", async () => {
    server.lists.push({ id: "party", name: "Party" })
    await open()
    const change = async (act_: () => Promise<void>) => {
      const old = later<unknown>()
      const before = listsNow()
      api.lists.mockReturnValueOnce(old.promise)
      await wait(LISTS_REFRESH_MS)
      await act_()
      await old.answer(before)
    }
    api.create.mockImplementation(async (_home: string, name: string) => {
      server.lists.push({ id: "trip", name })
      return listNow("trip")
    })
    await change(async () => {
      await click("List")
      await click("Trip")
      await click("Create list")
    })
    expect(button(/^Trip\s?0$/).getAttribute("aria-pressed")).toBe("true")

    api.rename.mockImplementation(async (_home: string, id: string, name: string) => {
      server.lists.find((list) => list.id === id)!.name = name
      return listNow(id)
    })
    await change(async () => {
      await click("Options for Trip")
      await click("Rename")
      fireEvent.change(screen.getByRole("textbox", { name: "Name" }), { target: { value: "Sea" } })
      await click("Save")
    })
    expect(button(/^Sea\s?0$/)).toBeTruthy()

    api.archive.mockImplementation(async (_home: string, id: string) => {
      server.lists = server.lists.filter((list) => list.id !== id)
    })
    await change(async () => {
      await click("Options for Sea")
      await click(/^Archive/)
    })
    expect(screen.queryByRole("button", { name: /^Sea/ })).toBeNull()
  })

  it("never shows the answer for a list I have left", async () => {
    server.lists.push({ id: "party", name: "Party" })
    server.items.push(item("Cake", { listId: "party" }))
    await open()
    const old = later<unknown>()
    api.items.mockReturnValueOnce(old.promise)
    await wait(ITEMS_REFRESH_MS)
    await click(/^Party\s?1$/)
    expect(names()).toEqual(["cake"])
    await old.answer(itemsNow("shopping"))
    expect(names()).toEqual(["cake"])
  })

  it("goes to another list when someone else archived mine", async () => {
    server.lists.push({ id: "party", name: "Party" })
    await open()
    await click(/^Party\s?0$/)
    server.lists.pop()
    await wait(ITEMS_REFRESH_MS)
    expect(names()).toEqual(["eggs"])
    expect(screen.queryByRole("button", { name: /^Party/ })).toBeNull()
  })

  it("keeps Undo for its 5 seconds, and ends as the server says", async () => {
    await open()
    await wait(ITEMS_REFRESH_MS - 1000)
    api.buy.mockImplementation(async () => {
      server.items[0] = item("Eggs", { boughtAt: "2026-11-21T12:00:00Z" })
      return server.items[0]
    })
    await click("Mark bought: Eggs")
    server.items = []
    await wait(1000)
    expect(screen.queryByText(/bought today/)).toBeNull()
    expect(button("Undo")).toBeTruthy()
    const gone = new ApiError("This item is no longer on the list.", 404, "validation")
    api.unbuy.mockRejectedValue(gone)
    await click("Undo")
    expect(names()).toEqual([])
    expect(screen.getByRole("alert").textContent).toBe(gone.message)

    // Brought back by someone else: back on the list, and Undo goes when its time is up.
    server.items = [item("Milk")]
    await wait(2 * ITEMS_REFRESH_MS)
    api.buy.mockImplementation(async () => ({ ...item("Milk"), boughtAt: "2026-11-21T12:00:00Z" }))
    await wait(ITEMS_REFRESH_MS - 1000)
    await click("Mark bought: Milk")
    await wait(1000)
    expect(names()).toEqual(["milk"])
    expect(button("Undo")).toBeTruthy()
    await wait(UNDO_MS)
    expect(screen.queryByRole("button", { name: "Undo" })).toBeNull()
  })

  it("keeps an open sheet whose item is gone, and says so when I save", async () => {
    await open()
    await click("More actions for Eggs")
    await click("Edit")
    const sheet = screen.getByRole("dialog", { name: "Edit item" })
    const name = within(sheet).getByRole("textbox", { name: "Item" })
    fireEvent.change(name, { target: { value: "Big eggs" } })
    server.items = []
    await wait(ITEMS_REFRESH_MS)
    expect(names()).toEqual([])
    expect(name).toHaveProperty("value", "Big eggs")
    api.update.mockRejectedValue(
      new ApiError("This item is no longer on the list.", 404, "validation"),
    )
    await click("Save")
    expect(screen.getByRole("alert").textContent).toBe("This item is no longer on the list.")
    // The row that opened the sheet is gone: the keyboard goes on at the field.
    expect(document.activeElement).toBe(field())
  })

  it("shows nothing of the household before after switching", async () => {
    // As the Board does it: a household has its own copy of the tab (board-screen.tsx).
    const { rerender } = render(<Lists householdId="one" key="one" />)
    await wait(0)
    const old = later<unknown>()
    api.items.mockReturnValueOnce(old.promise)
    await wait(ITEMS_REFRESH_MS)
    const before = itemsNow("shopping")
    server.items = [item("Cake")]
    rerender(<Lists householdId="two" key="two" />)
    expect(names()).toEqual([])
    await wait(0)
    await old.answer(before)
    expect(names()).toEqual(["cake"])
  })
})
