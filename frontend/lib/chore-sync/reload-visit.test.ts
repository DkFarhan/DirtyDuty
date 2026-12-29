// @vitest-environment jsdom

import { afterEach, describe, expect, it, vi } from "vitest"
import { keepForReload, keepVisit, screenOpened, takeReloadVisit } from "./reload-visit"

const visit = { screen: "board-post" as const, view: { boardPostId: "post-1" }, uid: "maya" }

describe("the screen kept across a reload", () => {
  afterEach(() => {
    vi.restoreAllMocks()
    window.sessionStorage.clear()
  })

  it("is given back once", () => {
    expect(keepForReload(visit)).toBe(true)
    expect(takeReloadVisit()).toEqual(visit)
    expect(takeReloadVisit()).toBeNull()
  })

  it("reloads once for a screen, and again only after its file has loaded", () => {
    expect(keepForReload(visit)).toBe(true)
    expect(keepForReload(visit)).toBe(false)
    expect(keepForReload({ ...visit, screen: "board" })).toBe(true)

    screenOpened("board-post")
    expect(keepForReload(visit)).toBe(true)
    expect(keepForReload({ ...visit, screen: "board" })).toBe(false)
  })

  it("is kept again for a reload the person asks for", () => {
    keepForReload(visit)
    takeReloadVisit()
    expect(keepForReload(visit)).toBe(false)
    keepVisit(visit)
    expect(takeReloadVisit()).toEqual(visit)
  })

  it("doesn't reload where that can't be remembered", () => {
    vi.spyOn(Storage.prototype, "setItem").mockImplementation(() => {
      throw new DOMException("full", "QuotaExceededError")
    })
    expect(keepForReload(visit)).toBe(false)
  })
})
