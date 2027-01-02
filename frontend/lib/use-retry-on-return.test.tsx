// @vitest-environment jsdom

import { act, cleanup, fireEvent, renderHook } from "@testing-library/react"
import { afterEach, describe, expect, it, vi } from "vitest"
import { useRetryOnReturn } from "./use-retry-on-return"

function deferred() {
  let resolve!: () => void
  const promise = new Promise<void>((settle) => (resolve = settle))
  return { promise, resolve }
}

describe("useRetryOnReturn", () => {
  afterEach(() => {
    cleanup()
    vi.restoreAllMocks()
    vi.useRealTimers()
  })

  it("tries again once when the connection or the app comes back, only after a failure", async () => {
    const first = deferred()
    const retry = vi.fn(() => first.promise)
    const { rerender } = renderHook(({ failed }) => useRetryOnReturn(failed, retry), {
      initialProps: { failed: false },
    })
    fireEvent(window, new Event("online"))
    expect(retry).not.toHaveBeenCalled()

    rerender({ failed: true })
    expect(retry).not.toHaveBeenCalled()
    // Both at once, as when the phone wakes up: one try.
    fireEvent(window, new Event("online"))
    fireEvent(document, new Event("visibilitychange"))
    expect(retry).toHaveBeenCalledTimes(1)

    // It failed again: the next return tries again, but not while the app is out of view.
    await act(async () => first.resolve())
    const visibility = vi.spyOn(document, "visibilityState", "get").mockReturnValue("hidden")
    fireEvent(document, new Event("visibilitychange"))
    expect(retry).toHaveBeenCalledTimes(1)
    visibility.mockReturnValue("visible")
    fireEvent(document, new Event("visibilitychange"))
    expect(retry).toHaveBeenCalledTimes(2)

    rerender({ failed: false })
    await act(async () => {})
    fireEvent(window, new Event("online"))
    expect(retry).toHaveBeenCalledTimes(2)
  })

  it("keeps trying a few times after the return, as a phone is online before it can connect", async () => {
    vi.useFakeTimers()
    const retry = vi.fn(async () => undefined)
    const { rerender } = renderHook(({ failed }) => useRetryOnReturn(failed, retry), {
      initialProps: { failed: true },
    })
    await act(() => vi.advanceTimersByTimeAsync(60_000))
    expect(retry).not.toHaveBeenCalled()

    fireEvent(window, new Event("online"))
    await act(async () => {})
    await act(() => vi.advanceTimersByTimeAsync(2_000))
    expect(retry).toHaveBeenCalledTimes(2)
    for (let i = 0; i < 4; i++) await act(() => vi.advanceTimersByTimeAsync(60_000))
    expect(retry).toHaveBeenCalledTimes(4)

    fireEvent(window, new Event("online"))
    await act(async () => {})
    rerender({ failed: false })
    await act(() => vi.advanceTimersByTimeAsync(60_000))
    expect(retry).toHaveBeenCalledTimes(5)
  })

  it("on its own, keeps trying while the app is in view, until it works", async () => {
    vi.useFakeTimers()
    const retry = vi.fn(async () => undefined)
    const { rerender } = renderHook(({ failed }) => useRetryOnReturn(failed, retry, true), {
      initialProps: { failed: true },
    })
    for (let i = 0; i < 20; i++) await act(() => vi.advanceTimersByTimeAsync(15_000))
    expect(retry.mock.calls.length).toBeGreaterThanOrEqual(15)
    expect(retry.mock.calls.length).toBeLessThanOrEqual(32)

    const visibility = vi.spyOn(document, "visibilityState", "get").mockReturnValue("hidden")
    const tried = retry.mock.calls.length
    await act(() => vi.advanceTimersByTimeAsync(300_000))
    expect(retry).toHaveBeenCalledTimes(tried)
    visibility.mockReturnValue("visible")
    fireEvent(document, new Event("visibilitychange"))
    expect(retry).toHaveBeenCalledTimes(tried + 1)

    await act(async () => {})
    rerender({ failed: false })
    await act(() => vi.advanceTimersByTimeAsync(300_000))
    expect(retry).toHaveBeenCalledTimes(tried + 1)
  })
})
