// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { handleSheetPop, openSheetEntry, resetSheetHistory } from "./sheet-history"

const onPop = (event: PopStateEvent) => void handleSheetPop(event.state)

describe("sheet history (F56)", () => {
  beforeEach(() => {
    resetSheetHistory()
    window.history.replaceState({ ddScreen: "dashboard" }, "", "/")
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
})
