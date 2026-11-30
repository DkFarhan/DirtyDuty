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
