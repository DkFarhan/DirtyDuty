// @vitest-environment jsdom

import { afterEach, beforeEach, expect, it, vi } from "vitest"

let rememberTappedAlert: typeof import("./tapped-alert").rememberTappedAlert
let takeTappedAlert: typeof import("./tapped-alert").takeTappedAlert

/** What's in memory is gone; the tab's storage is still there. */
async function loadPageAgain() {
  vi.resetModules()
  ;({ rememberTappedAlert, takeTappedAlert } = await import("./tapped-alert"))
}

beforeEach(loadPageAgain)

afterEach(() => {
  vi.restoreAllMocks()
  sessionStorage.clear()
  localStorage.clear()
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

it("never brings back an older alert after a page load when the latest couldn't be stored", async () => {
  rememberTappedAlert("older")
  const setItem = vi.spyOn(Storage.prototype, "setItem").mockImplementation(() => {
    throw new Error("full")
  })
  rememberTappedAlert("latest")
  setItem.mockRestore()

  await loadPageAgain()
  expect(takeTappedAlert()).toBeNull()
})

it("stores the latest over an older one that can't be removed", async () => {
  rememberTappedAlert("older")
  vi.spyOn(Storage.prototype, "removeItem").mockImplementation(() => {
    throw new Error("blocked")
  })
  rememberTappedAlert("latest")

  await loadPageAgain()
  expect(takeTappedAlert()).toBe("latest")
  // Handed over, so the next page load doesn't get it again either.
  await loadPageAgain()
  expect(takeTappedAlert()).toBeNull()
})

it("never brings back an older alert after a page load when it can't be removed or replaced", async () => {
  rememberTappedAlert("older")
  const { setItem, removeItem } = Storage.prototype
  vi.spyOn(Storage.prototype, "setItem").mockImplementation(function (this: Storage, key, value) {
    if (this === sessionStorage) throw new Error("full")
    setItem.call(this, key, value)
  })
  vi.spyOn(Storage.prototype, "removeItem").mockImplementation(function (this: Storage, key) {
    if (this === sessionStorage) throw new Error("blocked")
    removeItem.call(this, key)
  })
  rememberTappedAlert("latest")
  vi.restoreAllMocks()

  await loadPageAgain()
  expect(takeTappedAlert()).toBeNull()

  // The same alert tapped again (or waiting in another tab) is a new entry.
  rememberTappedAlert("older")
  await loadPageAgain()
  expect(takeTappedAlert()).toBe("older")
})
