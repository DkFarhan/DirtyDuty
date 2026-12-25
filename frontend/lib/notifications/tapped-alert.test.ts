// @vitest-environment jsdom

import { afterEach, expect, it, vi } from "vitest"
import { rememberTappedAlert, takeTappedAlert } from "./tapped-alert"

afterEach(() => {
  vi.restoreAllMocks()
  sessionStorage.clear()
})

it("hands over the alert tapped last when it couldn't be stored over an older one", () => {
  rememberTappedAlert("older")
  vi.spyOn(Storage.prototype, "setItem").mockImplementation(() => {
    throw new Error("full")
  })
  rememberTappedAlert("latest")

  expect(takeTappedAlert()).toBe("latest")
  expect(takeTappedAlert()).toBeNull()
})

it("hands it over once when the stored one can't be removed", () => {
  rememberTappedAlert("latest")
  vi.spyOn(Storage.prototype, "removeItem").mockImplementation(() => {
    throw new Error("blocked")
  })

  expect(takeTappedAlert()).toBe("latest")
  expect(takeTappedAlert()).toBeNull()
  rememberTappedAlert("next")
  expect(takeTappedAlert()).toBe("next")
})
