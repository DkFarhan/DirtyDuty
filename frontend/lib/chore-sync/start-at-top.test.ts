// @vitest-environment jsdom
import { afterEach, beforeEach, expect, it, vi } from "vitest"
import { screenChanges, startAtTop } from "./start-at-top"

const scrollTo = vi.fn()

beforeEach(() => {
  vi.stubGlobal("scrollY", 900)
  vi.stubGlobal("scrollTo", scrollTo)
  scrollTo.mockClear()
})
afterEach(() => vi.unstubAllGlobals())

it("opens a screen at its top, once", () => {
  screenChanges(true)
  startAtTop()
  startAtTop()
  expect(scrollTo).toHaveBeenCalledTimes(1)
  expect(scrollTo).toHaveBeenCalledWith({ top: 0, behavior: "instant" })
})

it("leaves Back and Forward where the person had been", () => {
  screenChanges(false)
  startAtTop()
  expect(scrollTo).not.toHaveBeenCalled()
})
