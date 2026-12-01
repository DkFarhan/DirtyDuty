// @vitest-environment jsdom

import { afterEach, beforeEach, describe, expect, it } from "vitest"
import { OVERLAY_TINTS, pushStatusBarTint } from "./status-bar-tint"

function meta() {
  return document.querySelector<HTMLMetaElement>('meta[name="theme-color"]')!.content
}

const flush = () => new Promise((resolve) => setTimeout(resolve, 0))

describe("pushStatusBarTint", () => {
  beforeEach(() => {
    document.head.innerHTML = '<meta name="theme-color" content="#061923">'
    document.documentElement.className = "dark"
  })

  afterEach(() => {
    document.documentElement.removeAttribute("style")
    document.body.removeAttribute("style")
  })

  it("tints the meta and canvas while open, for the app's theme, and restores on close", () => {
    const pop = pushStatusBarTint(OVERLAY_TINTS.stories)
    expect(meta()).toBe("#0a2c35")
    expect(document.body.style.backgroundColor).toBe("rgb(10, 44, 53)")

    pop()
    expect(meta()).toBe("#061923")
    expect(document.body.style.backgroundColor).toBe("")
    expect(document.documentElement.style.backgroundColor).toBe("")
  })

  it("keeps the top overlay's tint until the last one closes", () => {
    const popStories = pushStatusBarTint(OVERLAY_TINTS.stories)
    const popSheet = pushStatusBarTint(OVERLAY_TINTS.sheet)
    expect(meta()).toBe("#04131a")
    popStories()
    expect(meta()).toBe("#04131a")
    popSheet()
    expect(meta()).toBe("#061923")
  })

  it("follows a switch to light while open and restores the light canvas", async () => {
    const pop = pushStatusBarTint(OVERLAY_TINTS.stories)
    document.documentElement.className = "light"
    await flush()
    expect(meta()).toBe("#f3fbf8")
    pop()
    expect(meta()).toBe("#edf8f4")
  })
})
