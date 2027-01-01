// @vitest-environment jsdom

import { cleanup, fireEvent, renderHook } from "@testing-library/react"
import { afterEach, expect, it, vi } from "vitest"
import { useClearOnReconnect } from "./connection"
import { CONNECTION_ERROR } from "./connection-message"

afterEach(cleanup)

it("takes the connection message away once the connection is back, and no other message", () => {
  const clear = vi.fn()
  const { rerender } = renderHook(({ message }) => useClearOnReconnect(message, clear), {
    initialProps: { message: "Enter a name." as string | null },
  })
  fireEvent(window, new Event("online"))
  expect(clear).not.toHaveBeenCalled()

  rerender({ message: CONNECTION_ERROR })
  expect(clear).not.toHaveBeenCalled()
  fireEvent(window, new Event("online"))
  expect(clear).toHaveBeenCalledTimes(1)
})
