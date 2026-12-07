// @vitest-environment jsdom

import { act, cleanup, renderHook } from "@testing-library/react"
import { afterEach, describe, expect, it } from "vitest"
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
    expect(window.history.state).toEqual({ ddScreen: "login" })

    act(() => result.current.navigate("register"))
    expect(window.history.length).toBe(startLength + 1)
    expect(window.history.state).toEqual({ ddScreen: "register" })

    // The same screen again adds nothing.
    act(() => result.current.navigate("register"))
    expect(window.history.length).toBe(startLength + 1)

    // Back: the browser fires popstate with the earlier entry's state; no new entry.
    act(() => {
      window.dispatchEvent(new PopStateEvent("popstate", { state: { ddScreen: "login" } }))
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
    expect(window.history.state).toEqual({ ddScreen: "welcome" })
  })

  it("keeps a signed-out screen through a reload, but not an app screen", () => {
    window.history.replaceState({ ddScreen: "forgot-password" }, "", "/")
    const reloaded = renderHook(() => useChoreSync(), { wrapper: wrapperFor("login") })
    expect(reloaded.result.current.screen).toBe("forgot-password")
    reloaded.unmount()

    window.history.replaceState({ ddScreen: "dashboard" }, "", "/")
    const app = renderHook(() => useChoreSync(), { wrapper: wrapperFor("login") })
    expect(app.result.current.screen).toBe("login")
  })

  it("leaves /reset-password for / (and its tab title) when moving to another screen", () => {
    window.history.replaceState(null, "", "/reset-password")
    document.title = "Reset password | DirtyDuty"
    const { result } = renderHook(() => useChoreSync(), {
      wrapper: wrapperFor("reset-password"),
    })

    act(() => result.current.navigate("login"))
    expect(window.location.pathname).toBe("/")
    expect(document.title).toBe("DirtyDuty — Keep your home running smoothly")
  })
})
