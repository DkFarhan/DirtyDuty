// @vitest-environment jsdom

import { afterEach, beforeEach, expect, it, vi } from "vitest"
import { forgetLastSignIn, readLastSignIn, rememberLastSignIn } from "./last-sign-in"

const KEY = "dirtyduty.last-sign-in"

beforeEach(() => window.localStorage.clear())
afterEach(() => vi.unstubAllGlobals())

it("keeps only the method, and forgets it", () => {
  expect(readLastSignIn()).toBeNull()
  rememberLastSignIn("email")
  expect(window.localStorage.getItem(KEY)).toBe("email")
  rememberLastSignIn("google")
  expect(readLastSignIn()).toBe("google")
  forgetLastSignIn()
  expect(window.localStorage.getItem(KEY)).toBeNull()
})

it.each(["", "Email", "apple"])("counts another stored value as none (%j)", (value) => {
  window.localStorage.setItem(KEY, value)
  expect(readLastSignIn()).toBeNull()
})

it("never throws when storage is blocked", () => {
  vi.stubGlobal(
    "window",
    Object.defineProperty({}, "localStorage", {
      get: () => {
        throw new DOMException("Blocked", "SecurityError")
      },
    }),
  )
  expect(readLastSignIn()).toBeNull()
  expect(() => rememberLastSignIn("email")).not.toThrow()
  expect(() => forgetLastSignIn()).not.toThrow()
})
