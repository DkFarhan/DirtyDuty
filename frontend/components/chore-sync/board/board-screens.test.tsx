// @vitest-environment jsdom

import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { ApiError } from "@/lib/auth/api"
import type { Board, BoardPost } from "@/lib/board/api"
import formStyles from "./board-post-form.module.css"

const mocks = vi.hoisted(() => ({
  board: vi.fn(),
  get: vi.fn(),
  create: vi.fn(),
  update: vi.fn(),
  seen: vi.fn(),
  remind: vi.fn(),
  gotIt: vi.fn(),
  remove: vi.fn(),
  navigate: vi.fn(),
  finishForm: vi.fn(),
  openBoardPost: vi.fn(),
  startChoreDraft: vi.fn(),
  invalidate: vi.fn(),
  role: "OWNER",
  boardPostId: "post-1" as string | null,
  editingId: null as string | null,
}))

vi.mock("@/lib/chore-sync/store", () => ({
  useChoreSync: () => ({
    state: { currentUser: { id: "me" } },
    navigate: mocks.navigate,
    finishForm: mocks.finishForm,
    editingBoardPostId: mocks.editingId,
    boardPostId: mocks.boardPostId,
    boardPostReturn: "board",
    openBoardPost: mocks.openBoardPost,
    openBoardPostForm: vi.fn(),
    startChoreDraft: mocks.startChoreDraft,
  }),
}))

vi.mock("@/lib/household/household-context", () => ({
  useHouseholds: () => ({
    activeHousehold: {
      id: "home-1",
      name: "Apt 1501",
      timezone: "UTC",
      currentUserRole: mocks.role,
    },
  }),
}))

vi.mock("@/lib/board/api", () => ({
  boardApi: {
    board: mocks.board,
    get: mocks.get,
    create: mocks.create,
    update: mocks.update,
    seen: mocks.seen,
    remind: mocks.remind,
    gotIt: mocks.gotIt,
    remove: mocks.remove,
  },
}))

vi.mock("@/lib/data-sync/data-sync-context", () => ({
  householdBoardResource: (id: string) => `${id}:board`,
  useDataSync: () => ({ invalidate: mocks.invalidate, revision: 0 }),
}))

import { BoardPostFormScreen } from "../screens/board-post-form-screen"
import { BoardPostScreen } from "../screens/board-post-screen"
import { BoardScreenView } from "./board-screen-view"
import { groupBoard } from "@/lib/board/board-view"

const members = [
  { userId: "me", displayName: "Farhan", role: "OWNER" },
  { userId: "ana", displayName: "Ana", role: "MEMBER" },
  { userId: "sam", displayName: "Sam", role: "MEMBER" },
]

function boardWith(posts: BoardPost[] = [], viewerIsAdmin = true): Board {
  return { posts, pastCount: 0, unseenCount: 0, viewerIsAdmin, members }
}

function eventPost(patch: Partial<BoardPost> = {}): BoardPost {
  return {
    id: "post-1",
    type: "EVENT",
    title: "Pest control visit",
    details: "Clear under the sinks.",
    eventDate: "2026-11-26",
    startTime: "10:00:00",
    endTime: "12:00:00",
    pinned: false,
    notifyMode: "EVERYONE",
    recipientUserIds: [],
    authorUserId: "me",
    authorDisplayName: "Farhan",
    handlerUserId: null,
    handlerDisplayName: null,
    fixedAt: null,
    fixedByDisplayName: null,
    pastAt: null,
    editedAt: null,
    createdAt: "2026-11-23T09:00:00Z",
    seenCount: 1,
    gotItCount: 1,
    audienceCount: 3,
    readers: [
      { userId: "me", displayName: "Farhan", author: true, seenAt: null, gotItAt: null },
      {
        userId: "ru",
        displayName: "Rubayet",
        author: false,
        seenAt: "2026-11-23T09:20:00Z",
        gotItAt: "2026-11-23T09:20:00Z",
      },
      {
        userId: "ana",
        displayName: "Ana",
        author: false,
        seenAt: "2026-11-23T09:50:00Z",
        gotItAt: null,
      },
      { userId: "sam", displayName: "Sam", author: false, seenAt: null, gotItAt: null },
    ],
    viewer: {
      author: true,
      seen: true,
      gotIt: false,
      forYou: false,
      canEdit: true,
      canDelete: true,
      canRemind: true,
      remindedAt: null,
      remindAgainAt: null,
    },
    ...patch,
  }
}

const titleInput = () => screen.getByLabelText("What's happening?") as HTMLInputElement
const row = (label: string) => screen.getByRole("button", { name: new RegExp(`^${label}`) })

async function renderForm() {
  render(<BoardPostFormScreen theme="dark" />)
  await screen.findByLabelText("What's happening?", undefined, { timeout: 5_000 })
}

describe("Board", () => {
  beforeEach(() => {
    // Monday, November 23 2026, 10:00 AM UTC.
    vi.useFakeTimers({ toFake: ["Date"] })
    vi.setSystemTime(new Date("2026-11-23T10:00:00Z"))
    for (const mock of Object.values(mocks)) {
      if (typeof mock === "function") mock.mockReset()
    }
    mocks.role = "OWNER"
    mocks.editingId = null
    mocks.board.mockResolvedValue(boardWith())
    mocks.create.mockResolvedValue(eventPost())
    mocks.seen.mockResolvedValue(undefined)
  })

  afterEach(() => {
    cleanup()
    vi.useRealTimers()
  })

  it("creates an event from a suggestion chip", async () => {
    await renderForm()
    fireEvent.click(screen.getByRole("button", { name: "Pest control visit" }))

    expect(titleInput().value).toBe("Pest control visit")
    expect(screen.getByRole("button", { name: "Event" }).getAttribute("aria-pressed")).toBe("true")
    expect((screen.getByLabelText(/Details/) as HTMLTextAreaElement).value).toContain("sinks")

    fireEvent.click(row("When"))
    const sheet = screen.getByRole("dialog", { name: "When is it?" })
    fireEvent.change(within(sheet).getByLabelText("Date"), { target: { value: "2026-11-26" } })
    fireEvent.click(within(sheet).getByRole("switch", { name: /All day/ }))
    fireEvent.click(within(sheet).getByRole("button", { name: "Done" }))
    expect(row("When").textContent).toContain("Thu, Nov 26 · 10:00 AM")
    expect(screen.getByTestId("board-post-summary").textContent).toBe(
      "Everyone gets it now, then a reminder Wed evening and Thu morning.",
    )

    fireEvent.click(screen.getByRole("button", { name: "Post" }))
    await waitFor(() => expect(mocks.create).toHaveBeenCalled())
    expect(mocks.create.mock.calls[0]).toEqual([
      "home-1",
      {
        type: "EVENT",
        title: "Pest control visit",
        details: "Clear under the kitchen and bathroom sinks the night before.",
        eventDate: "2026-11-26",
        startTime: "10:00",
        endTime: null,
        pinned: false,
        notifyMode: "EVERYONE",
        recipientUserIds: [],
        urgent: false,
      },
    ])
    await waitFor(() => expect(mocks.finishForm).toHaveBeenCalledWith("board"))
  })

  it("asks before Cancel or Back drops a typed post, and warns before a reload (F57, F40)", async () => {
    await renderForm()
    // Nothing typed: Cancel just leaves.
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }))
    expect(mocks.navigate).toHaveBeenCalledWith("board")
    mocks.navigate.mockClear()

    fireEvent.change(titleInput(), { target: { value: "Plumber coming" } })
    fireEvent.click(screen.getByRole("button", { name: "Cancel" }))
    const dialog = screen.getByRole("dialog", { name: "Discard this post?" })
    expect(mocks.navigate).not.toHaveBeenCalled()
    const unload = new Event("beforeunload", { cancelable: true })
    window.dispatchEvent(unload)
    expect(unload.defaultPrevented).toBe(true)

    fireEvent.click(within(dialog).getByRole("button", { name: "Discard" }))
    expect(mocks.navigate).toHaveBeenCalledWith("board")
  })

  it("posts an urgent heads-up that notifies everyone even during quiet hours", async () => {
    await renderForm()
    fireEvent.change(titleInput(), { target: { value: "Water leak in the hall" } })
    const urgent = screen.getByRole("switch", { name: /Urgent/ })
    expect(urgent.getAttribute("aria-checked")).toBe("false")
    expect(urgent.textContent).toContain("Notifies everyone even during quiet hours")

    // One urgent post an hour: the server's message shows as written.
    mocks.create.mockRejectedValueOnce(
      new ApiError("You can post one urgent post an hour. Try again at 3:40 PM.", 409, "conflict"),
    )
    fireEvent.click(urgent)
    expect(urgent.getAttribute("aria-checked")).toBe("true")
    fireEvent.click(screen.getByRole("button", { name: "Post" }))
    expect(
      await screen.findByText("You can post one urgent post an hour. Try again at 3:40 PM."),
    ).toBeTruthy()
    expect(mocks.create.mock.calls[0][1]).toMatchObject({ urgent: true })

    fireEvent.click(screen.getByRole("button", { name: "Post" }))
    await waitFor(() => expect(mocks.finishForm).toHaveBeenCalledWith("board"))
    expect(mocks.create.mock.calls[1][1]).toMatchObject({ urgent: true })
  })

  it("labels an urgent post on its card", () => {
    const post = eventPost({
      id: "urgent-1",
      type: "HEADS_UP",
      eventDate: null,
      startTime: null,
      urgent: true,
      title: "Water leak",
    })
    render(
      <BoardScreenView
        busyIds={[]}
        feedback={null}
        groups={groupBoard([post])}
        householdName="Apt 1501"
        onCompose={vi.fn()}
        onFix={vi.fn()}
        onGotIt={vi.fn()}
        onMakeChore={vi.fn()}
        onNavigate={vi.fn()}
        onOpenPast={vi.fn()}
        onOpenPost={vi.fn()}
        onRetry={vi.fn()}
        pastCount={0}
        status="loaded"
        theme="dark"
        unseenCount={0}
        viewerIsAdmin={false}
      />,
    )
    expect(
      within(screen.getByRole("article", { name: "Water leak" })).getByText("Urgent"),
    ).toBeTruthy()
  })

  it("notifies only the people picked, and needs at least one", async () => {
    await renderForm()
    fireEvent.change(titleInput(), { target: { value: "Package for Ana at the door" } })
    fireEvent.click(row("Type"))
    fireEvent.click(screen.getByRole("radio", { name: /Heads-up/ }))

    fireEvent.click(row("Notify"))
    let sheet = screen.getByRole("dialog", { name: "Who gets a notification?" })
    // The author isn't offered: they are never notified.
    expect(within(sheet).queryByRole("checkbox", { name: /Farhan/ })).toBeNull()
    fireEvent.click(within(sheet).getByRole("radio", { name: /Pick people/ }))
    fireEvent.click(within(sheet).getByRole("button", { name: "Done" }))
    expect(within(sheet).getByRole("alert").textContent).toBe("Pick at least one person.")
    fireEvent.click(within(sheet).getByRole("checkbox", { name: /Ana/ }))
    fireEvent.click(within(sheet).getByRole("button", { name: "Done" }))

    expect(row("Notify").textContent).toContain("Ana")
    expect(screen.getByTestId("board-post-summary").textContent).toBe(
      "Only Ana gets a notification. Everyone can still see it on the board for 7 days.",
    )
    fireEvent.click(row("Notify"))
    sheet = screen.getByRole("dialog", { name: "Who gets a notification?" })
    expect(within(sheet).getByRole("checkbox", { name: /Ana/ }).getAttribute("aria-checked")).toBe(
      "true",
    )
    fireEvent.click(within(sheet).getByRole("button", { name: "Done" }))

    fireEvent.click(screen.getByRole("button", { name: "Post" }))
    await waitFor(() => expect(mocks.create).toHaveBeenCalled())
    expect(mocks.create.mock.calls[0][1]).toMatchObject({
      type: "HEADS_UP",
      notifyMode: "PICKED",
      recipientUserIds: ["ana"],
    })
  })

  it("shows who got it, saw it or hasn't, and reminds the rest once", async () => {
    mocks.get.mockResolvedValue(eventPost())
    mocks.remind.mockResolvedValue(
      eventPost({
        viewer: {
          ...eventPost().viewer,
          remindedAt: "2026-11-23T10:00:00Z",
          remindAgainAt: "2026-11-23T12:00:00Z",
        },
      }),
    )
    render(<BoardPostScreen theme="dark" />)
    const seenCard = (
      await screen.findByRole("heading", { name: "Seen by 1 of 3" }, { timeout: 5_000 })
    ).closest("section")!
    const status = (name: string) => within(seenCard).getByText(name).closest("li")!.textContent
    expect(status("Farhan")).toContain("Posted")
    expect(status("Rubayet")).toContain("Got it · 40 min ago")
    expect(status("Ana")).toContain("Seen · 10 min ago")
    expect(status("Sam")).toContain("Not seen yet")

    fireEvent.click(within(seenCard).getByRole("button", { name: "Remind Sam" }))
    await waitFor(() => expect(mocks.remind).toHaveBeenCalledWith("home-1", "post-1"))
    const sent = await within(seenCard).findByRole("button", { name: /Reminder sent/ })
    expect(sent.getAttribute("aria-disabled")).toBe("true")
    expect(within(seenCard).getByText(/You can remind Sam again at 12:00 PM\./)).toBeTruthy()
    // The author doesn't confirm their own post.
    expect(screen.queryByRole("button", { name: /Got it/ })).toBeNull()
  })

  it("hides Pin and Make it a chore from members", async () => {
    mocks.role = "MEMBER"
    mocks.board.mockResolvedValue(boardWith([], false))
    await renderForm()
    fireEvent.change(titleInput(), { target: { value: "Guests staying" } })
    expect(screen.queryByRole("switch", { name: /Pin to house info/ })).toBeNull()
    cleanup()

    const notMine = eventPost({
      authorUserId: "ana",
      viewer: {
        ...eventPost().viewer,
        author: false,
        canEdit: false,
        canDelete: false,
        canRemind: false,
      },
    })
    mocks.get.mockResolvedValue(notMine)
    render(<BoardPostScreen theme="light" />)
    await screen.findByRole("heading", { name: "Seen by 1 of 3" }, { timeout: 5_000 })
    expect(screen.queryByRole("button", { name: /Make it a chore/ })).toBeNull()
    expect(screen.queryByRole("button", { name: /Delete post/ })).toBeNull()
    // F41: icon and label sit on one line in an inline-flex button, as Home's "I did it".
    const gotIt = screen.getByRole("button", { name: /Got it/ })
    expect(gotIt.className).toContain(formStyles.iconButton)
    expect(gotIt.querySelector("svg.lucide-check")).toBeTruthy()
    expect(gotIt.textContent?.trim()).toBe("Got it")
    cleanup()

    const view = (viewerIsAdmin: boolean) =>
      render(
        <BoardScreenView
          busyIds={[]}
          feedback={null}
          groups={groupBoard([notMine])}
          householdName="Apt 1501"
          onCompose={vi.fn()}
          onFix={vi.fn()}
          onGotIt={vi.fn()}
          onMakeChore={vi.fn()}
          onNavigate={vi.fn()}
          onOpenPast={vi.fn()}
          onOpenPost={vi.fn()}
          onRetry={vi.fn()}
          pastCount={0}
          status="loaded"
          theme="dark"
          unseenCount={0}
          viewerIsAdmin={viewerIsAdmin}
        />,
      )
    view(false)
    expect(screen.queryByRole("button", { name: /Make it a chore/ })).toBeNull()
    cleanup()
    view(true)
    expect(screen.getByRole("button", { name: /Make it a chore/ })).toBeTruthy()

    // Owners and admins can pin.
    cleanup()
    mocks.role = "OWNER"
    mocks.board.mockResolvedValue(boardWith([], true))
    await renderForm()
    fireEvent.change(titleInput(), { target: { value: "Wi-Fi password" } })
    expect(screen.getByRole("switch", { name: /Pin to house info/ })).toBeTruthy()
  })

  // ---- Repeating events (C1) -------------------------------------------------------------------

  const series = {
    id: "series-1",
    rule: "FREQ=MONTHLY;BYMONTHDAY=26",
    startsOn: "2026-11-26",
    endsOn: null,
    remainingCount: null,
    canEdit: true,
  }

  it("repeats an event every month, and a repeating event can't be pinned", async () => {
    await renderForm()
    // An event suggestion picks the type; then the title is changed.
    fireEvent.click(screen.getByRole("button", { name: "Pest control visit" }))
    fireEvent.change(titleInput(), { target: { value: "Bins out" } })
    // Pinned first: turning repeat on unpins.
    fireEvent.click(screen.getByRole("switch", { name: /Pin to house info/ }))
    fireEvent.click(row("When"))
    const sheet = screen.getByRole("dialog", { name: "When is it?" })
    fireEvent.change(within(sheet).getByLabelText("Date"), { target: { value: "2026-11-26" } })
    const repeats = within(sheet).getByRole("radiogroup", { name: "Repeats" })
    expect(
      within(repeats)
        .getByRole("radio", { name: /Doesn't repeat/ })
        .getAttribute("aria-checked"),
    ).toBe("true")
    expect(within(repeats).getByRole("radio", { name: /Every week/ }).textContent).toContain(
      "On Thursdays",
    )
    fireEvent.click(within(repeats).getByRole("radio", { name: /Every month/ }))
    fireEvent.click(within(sheet).getByRole("button", { name: "Done" }))

    expect(screen.getByTestId("board-post-repeat").textContent).toBe(
      "Repeats every month on the 26th",
    )
    const pin = screen.getByRole("switch", { name: /Pin to house info/ })
    expect(pin.getAttribute("aria-checked")).toBe("false")
    expect((pin as HTMLButtonElement).disabled).toBe(true)
    expect(pin.textContent).toContain("A repeating event can't be pinned.")

    // Heads-up (which can be pinned), pinned, then back to an event: the repeat is back, unpinned.
    fireEvent.click(screen.getByRole("button", { name: "Heads-up" }))
    fireEvent.click(screen.getByRole("switch", { name: /Pin to house info/ }))
    fireEvent.click(screen.getByRole("button", { name: "Event" }))
    expect(
      screen.getByRole("switch", { name: /Pin to house info/ }).getAttribute("aria-checked"),
    ).toBe("false")

    fireEvent.click(screen.getByRole("button", { name: "Post" }))
    await waitFor(() => expect(mocks.create).toHaveBeenCalled())
    expect(mocks.create.mock.calls[0][1]).toMatchObject({
      type: "EVENT",
      eventDate: "2026-11-26",
      pinned: false,
      repeatRule: "FREQ=MONTHLY;BYMONTHDAY=26",
      repeatEndsOn: null,
    })
  })

  it("uses the chore form's custom editor for a custom repeat, without due time, start or seasons", async () => {
    await renderForm()
    // An event suggestion picks the type; then the title is changed.
    fireEvent.click(screen.getByRole("button", { name: "Pest control visit" }))
    fireEvent.change(titleInput(), { target: { value: "Water the plants" } })
    fireEvent.click(row("When"))
    let sheet = screen.getByRole("dialog", { name: "When is it?" })
    fireEvent.change(within(sheet).getByLabelText("Date"), { target: { value: "2026-11-26" } })
    fireEvent.click(within(sheet).getByRole("radio", { name: /Custom…/ }))

    sheet = screen.getByRole("dialog", { name: "Custom repeat" })
    expect(within(sheet).queryByText("Due time")).toBeNull()
    expect(within(sheet).queryByText("Starts")).toBeNull()
    expect(
      within(sheet).queryByRole("switch", { name: /Active months|Only some months/ }),
    ).toBeNull()
    fireEvent.click(within(sheet).getByRole("button", { name: "Use this repeat" }))

    sheet = screen.getByRole("dialog", { name: "When is it?" })
    expect(
      within(sheet)
        .getByRole("radio", { name: /Custom…/ })
        .getAttribute("aria-checked"),
    ).toBe("true")
    fireEvent.click(within(sheet).getByRole("button", { name: "Done" }))
    expect(screen.getByTestId("board-post-repeat").textContent).toBe("Repeats every week")
  })

  it("asks which dates an edit of a repeating event changes", async () => {
    mocks.editingId = "post-1"
    mocks.get.mockResolvedValue(eventPost({ series }))
    mocks.update.mockResolvedValue(eventPost({ series }))
    await renderForm()
    fireEvent.change(titleInput(), { target: { value: "Bins out (green)" } })
    fireEvent.click(screen.getByRole("button", { name: "Save" }))

    const sheet = screen.getByRole("dialog", { name: "Pest control visit" })
    expect(within(sheet).getByText(/Repeating event/)).toBeTruthy()
    expect(mocks.update).not.toHaveBeenCalled()
    fireEvent.click(within(sheet).getByRole("button", { name: /Just this one/ }))
    await waitFor(() => expect(mocks.update).toHaveBeenCalled())
    expect(mocks.update.mock.calls[0][2]).toMatchObject({
      title: "Bins out (green)",
      scope: "THIS",
      repeatRule: "FREQ=MONTHLY;BYMONTHDAY=26",
    })

    // Moving this one date keeps the repeat's rule, so "Just this one" still applies.
    fireEvent.click(row("When"))
    const move = screen.getByRole("dialog", { name: "When is it?" })
    fireEvent.change(within(move).getByLabelText("Date"), { target: { value: "2026-11-27" } })
    fireEvent.click(within(move).getByRole("button", { name: "Done" }))
    fireEvent.click(screen.getByRole("button", { name: "Save" }))
    const moved = screen.getByRole("dialog", { name: "Pest control visit" })
    expect(
      (within(moved).getByRole("button", { name: /Just this one/ }) as HTMLButtonElement).disabled,
    ).toBe(false)
    fireEvent.click(within(moved).getByRole("button", { name: /Just this one/ }))
    await waitFor(() => expect(mocks.update).toHaveBeenCalledTimes(2))
    expect(mocks.update.mock.calls[1][2]).toMatchObject({
      eventDate: "2026-11-27",
      scope: "THIS",
      repeatRule: "FREQ=MONTHLY;BYMONTHDAY=26",
    })

    // A new repeat can only change this and all future dates.
    fireEvent.click(row("When"))
    const when = screen.getByRole("dialog", { name: "When is it?" })
    fireEvent.click(within(when).getByRole("radio", { name: /Every week/ }))
    fireEvent.click(within(when).getByRole("button", { name: "Done" }))
    fireEvent.click(screen.getByRole("button", { name: "Save" }))
    const scope = screen.getByRole("dialog", { name: "Pest control visit" })
    expect(
      (within(scope).getByRole("button", { name: /Just this one/ }) as HTMLButtonElement).disabled,
    ).toBe(true)
    fireEvent.click(within(scope).getByRole("button", { name: /This and all future/ }))
    await waitFor(() => expect(mocks.update).toHaveBeenCalledTimes(3))
    expect(mocks.update.mock.calls[2][2]).toMatchObject({
      scope: "ALL_FUTURE",
      // The preset follows the date it's chosen for: Friday the 27th now.
      repeatRule: "FREQ=WEEKLY;BYDAY=FR",
    })
  })

  it("shows the repeat on the card and the details, and deletes one date or the series", async () => {
    const post = eventPost({
      series: { ...series, remainingCount: 4, rule: "FREQ=MONTHLY;BYMONTHDAY=26;COUNT=6" },
    })
    render(
      <BoardScreenView
        busyIds={[]}
        feedback={null}
        groups={groupBoard([post])}
        householdName="Apt 1501"
        onCompose={vi.fn()}
        onFix={vi.fn()}
        onGotIt={vi.fn()}
        onMakeChore={vi.fn()}
        onNavigate={vi.fn()}
        onOpenPast={vi.fn()}
        onOpenPost={vi.fn()}
        onRetry={vi.fn()}
        pastCount={0}
        status="loaded"
        theme="dark"
        unseenCount={0}
        viewerIsAdmin
      />,
    )
    expect(screen.getByTestId("board-repeat-chip").textContent).toBe(
      "Repeats every month on the 26th · 4 more times",
    )
    cleanup()

    mocks.get.mockResolvedValue(post)
    mocks.remove.mockResolvedValue(undefined)
    render(<BoardPostScreen theme="light" />)
    expect(
      (await screen.findByTestId("board-repeat-chip", undefined, { timeout: 5_000 })).textContent,
    ).toBe("Repeats every month on the 26th · 4 more times")
    fireEvent.click(screen.getByRole("button", { name: /Delete post/ }))
    const sheet = screen.getByRole("dialog", { name: "Pest control visit" })
    expect(
      within(sheet)
        .getAllByRole("button")
        .map((b) => b.textContent),
    ).toEqual([
      expect.stringContaining("Delete just this one"),
      expect.stringContaining("Delete this and all future"),
      expect.stringContaining("Stop repeating"),
      "",
    ])
    fireEvent.click(within(sheet).getByRole("button", { name: /Stop repeating/ }))
    await waitFor(() =>
      expect(mocks.remove).toHaveBeenCalledWith("home-1", "post-1", "STOP", "series-1"),
    )

    fireEvent.click(screen.getByRole("button", { name: /Delete post/ }))
    fireEvent.click(
      within(screen.getByRole("dialog", { name: "Pest control visit" })).getByRole("button", {
        name: /Delete just this one/,
      }),
    )
    await waitFor(() =>
      expect(mocks.remove).toHaveBeenCalledWith("home-1", "post-1", "THIS", "series-1"),
    )
  })
})

describe("BoardPostScreen without its post", () => {
  afterEach(() => {
    cleanup()
    mocks.boardPostId = "post-1"
  })

  it("says the post is gone and offers no action when Back refused another user's post", () => {
    for (const mock of Object.values(mocks)) {
      if (typeof mock === "function") mock.mockReset()
    }
    mocks.boardPostId = null
    render(<BoardPostScreen theme="light" />)

    expect(screen.getByRole("alert").textContent).toBe("This post is no longer available.")
    expect(screen.getAllByRole("button").map((button) => button.textContent?.trim())).not.toContain(
      "Delete",
    )
    const backButtons = screen.getAllByRole("button", { name: "Back" })
    fireEvent.click(backButtons[backButtons.length - 1])
    expect(mocks.navigate).toHaveBeenCalledWith("board")
    expect(mocks.get).not.toHaveBeenCalled()
    expect(mocks.update).not.toHaveBeenCalled()
    expect(mocks.gotIt).not.toHaveBeenCalled()
    expect(mocks.remind).not.toHaveBeenCalled()
  })
})
