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
})
