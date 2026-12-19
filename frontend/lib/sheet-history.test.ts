// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { handleSheetPop, openSheetEntry, resetSheetHistory } from "./sheet-history"

/** The screen the app shows: what the store's popstate handler would restore. */
let shown: unknown
const onPop = (event: PopStateEvent) => {
  if (!handleSheetPop(event.state)) shown = event.state?.ddScreen
}

function goTo(delta: number, settle: (state: unknown) => boolean) {
  window.history.go(delta)
  return vi.waitFor(() => expect(settle(window.history.state)).toBe(true))
}

describe("sheet history (F56)", () => {
  beforeEach(() => {
    resetSheetHistory()
    window.history.replaceState({ ddScreen: "dashboard" }, "", "/")
    shown = "dashboard"
    window.addEventListener("popstate", onPop)
  })

  afterEach(() => {
    window.removeEventListener("popstate", onPop)
    resetSheetHistory()
  })

  it("takes both entries off when two stacked sheets close before the first pop lands", async () => {
    const start = window.history.length
    const closeLower = openSheetEntry(() => undefined)
    const closeUpper = openSheetEntry(() => undefined)
    expect(window.history.length).toBe(start + 2)

    // Escape closes both at once, the lower one first.
    closeLower()
    closeUpper()

    await vi.waitFor(() => expect(window.history.state?.ddSheet).toBeUndefined())
    expect(window.history.state?.ddScreen).toBe("dashboard")
    // Settled there: nothing more is taken off.
    await new Promise((resolve) => setTimeout(resolve, 50))
    expect(window.history.state?.ddSheet).toBeUndefined()
    expect(window.history.state?.ddScreen).toBe("dashboard")
  })

  it("does the same when the upper sheet closes first", async () => {
    const closeLower = openSheetEntry(() => undefined)
    const closeUpper = openSheetEntry(() => undefined)

    closeUpper()
    closeLower()

    await vi.waitFor(() => expect(window.history.state?.ddSheet).toBeUndefined())
    expect(window.history.state?.ddScreen).toBe("dashboard")
  })

  describe("the user's Back and Forward through a retired sheet entry", () => {
    let close: () => void
    beforeEach(() => {
      // Home, then My Chores with a sheet open on it.
      window.history.pushState({ ddScreen: "my-chores" }, "", "/")
      shown = "my-chores"
      close = openSheetEntry(() => undefined)
    })

    const onMyChores = (state: unknown) =>
      (state as { ddScreen?: string; ddSheet?: string } | null)?.ddScreen === "my-chores" &&
      (state as { ddSheet?: string }).ddSheet === undefined
    const onHome = (state: unknown) =>
      (state as { ddScreen?: string } | null)?.ddScreen === "dashboard"

    it("Back, Forward, Back: closes the sheet, stays on My Chores, then goes Home", async () => {
      // Back closes the sheet and stays on My Chores.
      await goTo(-1, onMyChores)
      expect(shown).toBe("my-chores")

      // Forward reaches the retired sheet entry: the app steps back off it, to My Chores.
      window.history.forward()
      await vi.waitFor(() => expect(onMyChores(window.history.state)).toBe(true))
      await new Promise((resolve) => setTimeout(resolve, 50))
      expect(onMyChores(window.history.state)).toBe(true)
      expect(shown).toBe("my-chores")

      // The next Back leaves My Chores for Home.
      await goTo(-1, onHome)
      expect(shown).toBe("dashboard")
    })

    it("jumping from Home straight to the retired sheet entry shows My Chores", async () => {
      await goTo(-1, onMyChores)
      await goTo(-1, onHome)
      expect(shown).toBe("dashboard")

      // The history menu picks the sheet entry two steps ahead.
      window.history.go(2)
      await vi.waitFor(() => expect(shown).toBe("my-chores"))
      expect(onMyChores(window.history.state)).toBe(true)

      await goTo(-1, onHome)
      expect(shown).toBe("dashboard")
    })

    it("closing the sheet itself never changes the screen", async () => {
      shown = "unchanged"
      close()
      await vi.waitFor(() => expect(onMyChores(window.history.state)).toBe(true))
      await new Promise((resolve) => setTimeout(resolve, 50))
      expect(shown).toBe("unchanged")
    })
  })
})
