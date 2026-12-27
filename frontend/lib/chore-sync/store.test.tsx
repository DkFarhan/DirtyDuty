// @vitest-environment jsdom

import { act, cleanup, renderHook, waitFor } from "@testing-library/react"
import { afterEach, describe, expect, it } from "vitest"
import { openSheetEntry, sheetHistorySettled } from "@/lib/sheet-history"
import { ChoreSyncProvider, useChoreSync } from "./store"

afterEach(cleanup)

describe("lastMainTab", () => {
  it("is remembered when the Board's Lists open a main tab without navigate()", () => {
    const { result } = renderHook(() => useChoreSync(), {
      wrapper: ({ children }) => (
        <ChoreSyncProvider initialScreen="dashboard">{children}</ChoreSyncProvider>
      ),
    })
    act(() => result.current.navigate("household"))
    expect(result.current.lastMainTab).toBe("household")

    act(() => result.current.openBoardLists("list-1"))
    expect(result.current.screen).toBe("board")
    expect(result.current.lastMainTab).toBe("board")

    // A post isn't a main tab: Back from Profile still goes to the Board.
    act(() => result.current.openBoardPost("post-1"))
    expect(result.current.lastMainTab).toBe("board")
  })
})

describe("browser history", () => {
  const wrapperFor =
    (initialScreen: Parameters<typeof ChoreSyncProvider>[0]["initialScreen"]) =>
    ({ children }: { children: React.ReactNode }) => (
      <ChoreSyncProvider initialScreen={initialScreen}>{children}</ChoreSyncProvider>
    )

  afterEach(() => {
    window.history.replaceState(null, "", "/")
    document.title = ""
  })

  it("pushes an entry for each screen the person opens, and Back shows it again", () => {
    window.history.replaceState(null, "", "/")
    const startLength = window.history.length
    const { result } = renderHook(() => useChoreSync(), { wrapper: wrapperFor("login") })
    expect(window.history.state).toMatchObject({ ddScreen: "login" })
    const loginEntry = window.history.state

    act(() => result.current.navigate("register"))
    expect(window.history.length).toBe(startLength + 1)
    expect(window.history.state).toMatchObject({ ddScreen: "register" })

    // The same screen again adds nothing (it updates its entry).
    act(() => result.current.navigate("register"))
    expect(window.history.length).toBe(startLength + 1)

    // Back: the browser fires popstate with the earlier entry's state; no new entry.
    act(() => {
      window.dispatchEvent(new PopStateEvent("popstate", { state: loginEntry }))
    })
    expect(result.current.screen).toBe("login")
    expect(window.history.length).toBe(startLength + 1)
  })

  it("replaces the entry for redirects the app makes by itself", () => {
    window.history.replaceState(null, "", "/")
    const startLength = window.history.length
    const { result } = renderHook(() => useChoreSync(), { wrapper: wrapperFor("login") })

    act(() => result.current.redirect("welcome"))
    expect(result.current.screen).toBe("welcome")
    expect(window.history.length).toBe(startLength)
    expect(window.history.state).toMatchObject({ ddScreen: "welcome" })
  })

  it("keeps the screen through a reload, in the same entry (F40)", () => {
    window.history.replaceState({ ddScreen: "forgot-password" }, "", "/")
    const reloaded = renderHook(() => useChoreSync(), { wrapper: wrapperFor("login") })
    expect(reloaded.result.current.screen).toBe("forgot-password")
    reloaded.unmount()

    // A signed-in sub-screen reopens (the auth guard still moves on if it isn't allowed)...
    const length = window.history.length
    window.history.replaceState({ ddScreen: "privacy-security" }, "", "/")
    const app = renderHook(() => useChoreSync(), { wrapper: wrapperFor("login") })
    expect(app.result.current.screen).toBe("privacy-security")
    expect(window.history.length).toBe(length)
    expect(window.history.state).toMatchObject({ ddScreen: "privacy-security" })
    app.unmount()

    // ...and a screen bound to a record (a post) reopens on its parent, without the record.
    window.history.replaceState({ ddScreen: "board-post" }, "", "/")
    const post = renderHook(() => useChoreSync(), { wrapper: wrapperFor("login") })
    expect(post.result.current.screen).toBe("board")
  })

  it("leaves /reset-password for /login (and its tab title) when moving to another screen", () => {
    window.history.replaceState(null, "", "/reset-password")
    document.title = "Reset password | DirtyDuty"
    const { result } = renderHook(() => useChoreSync(), {
      wrapper: wrapperFor("reset-password"),
    })

    act(() => result.current.navigate("login"))
    expect(window.location.pathname).toBe("/login")
    expect(document.title).toBe("Sign in | DirtyDuty")

    // Signed in: the app is at "/", with its own title.
    act(() => result.current.redirect("welcome"))
    expect(window.location.pathname).toBe("/")
    expect(document.title).toBe("DirtyDuty — Keep your home running smoothly")
  })

  it("ends at the last screen's address when the changes had to wait for a closing sheet", async () => {
    window.history.replaceState(null, "", "/")
    const { result } = renderHook(() => useChoreSync(), { wrapper: wrapperFor("dashboard") })
    openSheetEntry(() => undefined)()
    expect(sheetHistorySettled()).toBe(false)
    act(() => result.current.redirect("login"))
    act(() => result.current.redirect("dashboard"))
    expect(sheetHistorySettled()).toBe(false)

    await waitFor(() => expect(sheetHistorySettled()).toBe(true))
    expect(window.history.state).toMatchObject({ ddScreen: "dashboard" })
    expect(window.location.pathname).toBe("/")
    expect(document.title).toBe("DirtyDuty — Keep your home running smoothly")
  })

  /** The browser's Back or Forward to an entry recorded earlier. */
  function popTo(state: unknown) {
    act(() => {
      window.dispatchEvent(new PopStateEvent("popstate", { state }))
    })
  }

  it("drops a sheet marker left by a reload with a Home sheet open from every screen entry", () => {
    // The reloaded entry still carries the closed sheet's marker from the earlier page load.
    window.history.replaceState({ ddScreen: "dashboard", ddSheet: "oldload:1" }, "", "/")
    const { result } = renderHook(() => useChoreSync(), { wrapper: wrapperFor("dashboard") })
    expect(window.history.state).toMatchObject({ ddScreen: "dashboard" })
    expect(window.history.state.ddSheet).toBeUndefined()

    act(() => result.current.navigate("my-chores"))
    expect(window.history.state).toMatchObject({ ddScreen: "my-chores" })
    expect(window.history.state.ddSheet).toBeUndefined()
    act(() => result.current.redirect("household"))
    expect(window.history.state).toMatchObject({ ddScreen: "household" })
    expect(window.history.state.ddSheet).toBeUndefined()
  })

  it("keeps Next.js's own keys on every entry it writes", () => {
    const nextKeys = { __NA: true, __PRIVATE_NEXTJS_INTERNALS_TREE: { tree: "kept" } }
    window.history.replaceState(nextKeys, "", "/")
    const { result } = renderHook(() => useChoreSync(), { wrapper: wrapperFor("dashboard") })
    expect(window.history.state).toMatchObject({ ...nextKeys, ddScreen: "dashboard" })

    act(() => result.current.navigate("my-chores"))
    expect(window.history.state).toMatchObject({ ...nextKeys, ddScreen: "my-chores" })
    act(() => result.current.redirect("household"))
    expect(window.history.state).toMatchObject({ ...nextKeys, ddScreen: "household" })
    act(() => result.current.setBoardTab("lists"))
    expect(window.history.state).toMatchObject(nextKeys)
  })

  it("brings back the chore each entry was editing, so Back never edits the wrong one", () => {
    window.history.replaceState(null, "", "/")
    const { result } = renderHook(() => useChoreSync(), { wrapper: wrapperFor("dashboard") })

    act(() => result.current.editChore("chore-a"))
    const choreA = window.history.state
    act(() => result.current.navigate("dashboard"))
    act(() => result.current.editChore("chore-b"))
    const choreB = window.history.state
    expect(result.current.editingChoreId).toBe("chore-b")

    popTo(choreA)
    expect(result.current.screen).toBe("edit-chore")
    expect(result.current.editingChoreId).toBe("chore-a")

    popTo(choreB)
    expect(result.current.editingChoreId).toBe("chore-b")
  })

  it("brings back each entry's Board post, its return screen, and the Board's tab", () => {
    window.history.replaceState(null, "", "/")
    const { result } = renderHook(() => useChoreSync(), { wrapper: wrapperFor("dashboard") })

    act(() => result.current.openBoardPost("post-1", "dashboard"))
    const first = window.history.state
    act(() => result.current.openBoardLists("list-9"))
    const lists = window.history.state
    act(() => result.current.openBoardPost("post-2"))
    expect(result.current.boardPostId).toBe("post-2")

    popTo(lists)
    expect(result.current.screen).toBe("board")
    expect(result.current.boardTab).toBe("lists")
    expect(result.current.requestedBoardListId).toBe("list-9")

    popTo(first)
    expect(result.current.screen).toBe("board-post")
    expect(result.current.boardPostId).toBe("post-1")
    expect(result.current.boardPostReturn).toBe("dashboard")
  })

  it("brings back every screen's selection the same way", () => {
    window.history.replaceState(null, "", "/")
    const { result } = renderHook(() => useChoreSync(), { wrapper: wrapperFor("dashboard") })
    const entries: unknown[] = []
    const record = (step: () => void) => {
      act(step)
      entries.push(window.history.state)
    }
    record(() => result.current.openAwayMode({ userId: "u-1", displayName: "Sam" }, "household"))
    record(() => result.current.openNotifications("board"))
    record(() => result.current.openTrophyCase("titles"))
    record(() => result.current.navigate("admin", "members"))
    record(() => result.current.openBoardPostForm("post-7"))
    record(() => result.current.startChoreDraft({ title: "Bins", returnTo: "board" }))
    record(() => result.current.navigate("privacy-security"))
    act(() => result.current.beginAccountDeletion("u-2"))
    entries[entries.length - 1] = window.history.state
    act(() => result.current.navigate("dashboard"))
    act(() => result.current.resetUserData())

    const checks: Array<() => void> = [
      () => {
        expect(result.current.awayTarget).toEqual({ userId: "u-1", displayName: "Sam" })
        expect(result.current.awayReturn).toBe("household")
      },
      () => {
        expect(result.current.screen).toBe("notifications")
        act(() => result.current.returnFromNotifications())
        expect(result.current.screen).toBe("board")
      },
      () => expect(result.current.trophyTab).toBe("titles"),
      () => expect(result.current.adminTab).toBe("members"),
      () => expect(result.current.editingBoardPostId).toBe("post-7"),
      () => expect(result.current.choreDraft).toEqual({ title: "Bins", returnTo: "board" }),
      () => expect(result.current.pendingAccountDeletionUserId).toBe("u-2"),
    ]
    checks.forEach((check, index) => {
      popTo(entries[index])
      check()
    })
  })

  it("opens a Board post or list from the URL without adding an entry", () => {
    window.history.replaceState(null, "", "/")
    const startLength = window.history.length
    const { result } = renderHook(() => useChoreSync(), { wrapper: wrapperFor("dashboard") })

    act(() => result.current.openBoardPost("post-1", "board", "replace"))
    expect(window.history.length).toBe(startLength)
    expect(window.history.state).toMatchObject({ ddScreen: "board-post" })
    act(() => result.current.openBoardLists("list-1", "replace"))
    expect(window.history.length).toBe(startLength)
    expect(window.history.state).toMatchObject({ ddScreen: "board" })

    // Opened by the person: a new entry each.
    act(() => result.current.openBoardPost("post-2"))
    expect(window.history.length).toBe(startLength + 1)
  })

  it("keeps the draft on the form's entry when the form clears it on the way out", () => {
    window.history.replaceState(null, "", "/")
    const { result } = renderHook(() => useChoreSync(), { wrapper: wrapperFor("board") })
    act(() => result.current.startChoreDraft({ title: "Bins", returnTo: "board" }))
    act(() => result.current.clearChoreDraft())
    // The live entry still has it.
    expect(window.history.state.ddView.choreDraft).toEqual({ title: "Bins", returnTo: "board" })
    const form = window.history.state
    act(() => result.current.navigate("board"))
    expect(result.current.choreDraft).toBeNull()

    popTo(form)
    expect(result.current.screen).toBe("create-chore")
    expect(result.current.choreDraft).toEqual({ title: "Bins", returnTo: "board" })
  })

  describe("in a tab shared by two accounts", () => {
    const userA = { id: "user-a", name: "Ann", avatar: "A", isAdmin: false }
    const userB = { id: "user-b", name: "Ben", avatar: "B", isAdmin: false }

    /** Back to {@link entry}: the browser makes it the current entry, then fires popstate. */
    function backTo(entry: unknown) {
      window.history.replaceState(entry, "")
      popTo(entry)
    }

    /** The current entry was rewritten for B: safe parent, default view, B as its owner. */
    function expectRewrittenForB(parent: string) {
      const entry = window.history.state
      expect(entry.ddScreen).toBe(parent)
      expect(entry.ddViewUid).toBe("user-b")
      expect(entry.ddView).toMatchObject({
        choreDraft: null,
        editingChoreId: null,
        boardPostId: null,
        boardPostReturn: "board",
        editingBoardPostId: null,
        awayTarget: null,
        pendingAccountDeletionUserId: null,
      })
    }

    it("never brings back another user's draft or record after a user change", () => {
      window.history.replaceState(null, "", "/")
      const { result } = renderHook(() => useChoreSync(), { wrapper: wrapperFor("dashboard") })
      act(() => result.current.setCurrentUser(userA))
      act(() => result.current.openBoardPost("private-post"))
      act(() => result.current.startChoreDraft({ title: "A's secret", returnTo: "board-post" }))
      const draftEntry = window.history.state
      expect(draftEntry.ddViewUid).toBe("user-a")
      act(() => result.current.editChore("chore-a"))
      const editEntry = window.history.state

      // A signs out, B signs in, in the same tab.
      act(() => result.current.resetUserData())
      act(() => result.current.redirect("login"))
      act(() => result.current.setCurrentUser(userB))
      act(() => result.current.redirect("dashboard"))

      backTo(draftEntry)
      expect(window.history.state.ddViewUid).not.toBe("user-a")
      expectRewrittenForB("admin")
      expect(result.current.screen).toBe("admin")
      expect(result.current.choreDraft).toBeNull()
      expect(result.current.boardPostId).toBeNull()

      backTo(editEntry)
      expectRewrittenForB("admin")
      expect(result.current.screen).toBe("admin")
      expect(result.current.editingChoreId).toBeNull()
    })

    it("sends every record-bound screen to its safe parent after a user change", () => {
      window.history.replaceState(null, "", "/")
      const { result } = renderHook(() => useChoreSync(), { wrapper: wrapperFor("dashboard") })
      act(() => result.current.setCurrentUser(userA))
      const entries: Array<[unknown, string]> = []
      act(() => result.current.openBoardPost("private-post"))
      entries.push([window.history.state, "board"])
      act(() => result.current.openBoardPostForm("private-post"))
      entries.push([window.history.state, "board"])
      act(() => result.current.openAwayMode({ userId: "member-x", displayName: "X" }, "household"))
      entries.push([window.history.state, "profile"])
      act(() => result.current.editChore("chore-a"))
      entries.push([window.history.state, "admin"])
      act(() => result.current.navigate("household-settings"))
      act(() => result.current.beginAccountDeletion("user-a"))
      const deletion = window.history.state

      act(() => result.current.resetUserData())
      act(() => result.current.setCurrentUser(userB))
      act(() => result.current.redirect("dashboard"))

      for (const [entry, parent] of entries) {
        popTo(entry)
        expect(result.current.screen).toBe(parent)
        expect(result.current.boardPostId).toBeNull()
        expect(result.current.editingBoardPostId).toBeNull()
        expect(result.current.awayTarget).toBeNull()
        expect(result.current.editingChoreId).toBeNull()
      }
      popTo(deletion)
      expect(result.current.screen).toBe("household-settings")
      expect(result.current.pendingAccountDeletionUserId).toBeNull()
    })

    it("still restores the full view for the same signed-in user", () => {
      window.history.replaceState(null, "", "/")
      const { result } = renderHook(() => useChoreSync(), { wrapper: wrapperFor("board") })
      act(() => result.current.setCurrentUser(userA))
      act(() => result.current.startChoreDraft({ title: "Bins", returnTo: "board" }))
      const form = window.history.state
      act(() => result.current.navigate("board"))

      popTo(form)
      expect(result.current.choreDraft).toEqual({ title: "Bins", returnTo: "board" })
    })
  })
})
