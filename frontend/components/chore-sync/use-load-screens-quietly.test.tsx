// @vitest-environment jsdom

import { act, cleanup, renderHook } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { lazyScreen } from "./lazy-screen"
import { useLoadScreensQuietly } from "./use-load-screens-quietly"

function fileOf(name: string, fetched: string[], fails = () => false) {
  return lazyScreen(() => {
    fetched.push(name)
    return fails() ? Promise.reject(new Error("gone")) : Promise.resolve(() => null)
  })
}

const wait = (ms: number) => act(() => vi.advanceTimersByTimeAsync(ms))

describe("loading the other screens quietly", () => {
  let fetched: string[] = []

  beforeEach(() => {
    fetched = []
    vi.useFakeTimers()
  })

  afterEach(() => {
    cleanup()
    vi.useRealTimers()
    Reflect.deleteProperty(navigator, "connection")
  })

  it("waits for the first screen, then fetches one after another in order", async () => {
    const screens = [fileOf("board", fetched), fileOf("progress", fetched)]
    const { rerender } = renderHook(({ ready }) => useLoadScreensQuietly(screens, ready), {
      initialProps: { ready: false },
    })
    await wait(10_000)
    expect(fetched).toEqual([])

    rerender({ ready: true })
    await wait(1000)
    expect(fetched).toEqual([])
    await wait(10_000)
    expect(fetched).toEqual(["board", "progress"])
  })

  it("fetches nothing when the browser asks to save data", async () => {
    Object.defineProperty(navigator, "connection", {
      configurable: true,
      value: { saveData: true },
    })
    const screens = [fileOf("board", fetched)]
    renderHook(() => useLoadScreensQuietly(screens, true))
    await wait(10_000)
    expect(fetched).toEqual([])
  })

  it("stops at a file it can't fetch, and goes on when the connection is back", async () => {
    let offline = true
    const screens = [fileOf("board", fetched, () => offline), fileOf("progress", fetched)]
    renderHook(() => useLoadScreensQuietly(screens, true))
    await wait(10_000)
    expect(fetched).toEqual(["board"])

    offline = false
    window.dispatchEvent(new Event("online"))
    await wait(10_000)
    expect(fetched).toEqual(["board", "board", "progress"])
  })
  it("goes on when the connection came back during a load that then fails", async () => {
    let fail: (error: Error) => void = () => {}
    const board = lazyScreen(() => {
      fetched.push("board")
      if (fetched.length > 1) return Promise.resolve(() => null)
      return new Promise<never>((_, reject) => (fail = reject))
    })
    const screens = [board, fileOf("progress", fetched)]
    renderHook(() => useLoadScreensQuietly(screens, true))
    await wait(3000)
    expect(fetched).toEqual(["board"])

    window.dispatchEvent(new Event("online"))
    fail(new Error("gone"))
    await wait(10_000)
    expect(fetched).toEqual(["board", "board", "progress"])
  })
})
