// @vitest-environment jsdom

import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { finishPendingLink, parseJoinInput, readPendingLink, savePendingLink } from "./pending-link"

const KEY = "dirtyduty.pending-household-link"
const DAY = 24 * 60 * 60 * 1000

/** Shaped like a server token (43 base64url characters); generated, never a literal. */
function randomLinkToken() {
  const bytes = crypto.getRandomValues(new Uint8Array(32))
  return btoa(String.fromCharCode(...bytes))
    .replace(/\+/g, "-")
    .replace(/\//g, "_")
    .replace(/=+$/, "")
}

/** Runs something as another tab: same localStorage, a sessionStorage of its own. */
function tab() {
  let own: Record<string, string> = {}
  return <T>(run: () => T): T => {
    const mine = { ...sessionStorage }
    const fill = (items: Record<string, string>) => {
      sessionStorage.clear()
      for (const [key, value] of Object.entries(items)) sessionStorage.setItem(key, value)
    }
    fill(own)
    try {
      return run()
    } finally {
      own = { ...sessionStorage }
      fill(mine)
    }
  }
}

beforeEach(() => {
  localStorage.clear()
  sessionStorage.clear()
})
afterEach(() => vi.restoreAllMocks())

describe("join input", () => {
  it("accepts only our own invite link or its bare token", () => {
    const token = randomLinkToken()
    const host = "app.example"
    expect(parseJoinInput(`  https://app.example/join/${token}\n`, host)).toEqual({
      kind: "link",
      token,
    })
    expect(parseJoinInput(`app.example/join/${token}?utm=x`, host)).toEqual({ kind: "link", token })
    expect(parseJoinInput(` ${token} `, host)).toEqual({ kind: "link", token })
    expect(parseJoinInput("   ", host)).toBeNull()
  })

  it("rejects codes, other sites and malformed links", () => {
    const token = randomLinkToken()
    const host = "app.example"
    for (const input of [
      "abCd12",
      "https://app.example/join/short",
      `https://evil.example/join/${token}`,
      `https://app.example/other/${token}`,
      `javascript:alert(1)//join/${token}`,
      "not a link at all",
    ]) {
      expect(parseJoinInput(input, host)).toEqual({ kind: "invalid" })
    }
  })
})

describe("pending household link", () => {
  it("keeps a link and whether to join after sign-in, for a week", () => {
    const token = randomLinkToken()
    const now = Date.now()
    savePendingLink(token, true, now)
    expect(readPendingLink(now + 6 * DAY)).toEqual({ token, autoJoin: true, savedAt: now })
    expect(readPendingLink(now + 8 * DAY)).toBeNull()
    expect(localStorage.length + sessionStorage.length).toBe(0)
  })

  it("ignores anything that isn't a link token, in either copy", () => {
    savePendingLink("not a token", true)
    expect(readPendingLink()).toBeNull()
    const token = randomLinkToken()
    savePendingLink(token, false)
    sessionStorage.setItem(KEY, "{broken")
    expect(readPendingLink()?.token).toBe(token)
    localStorage.setItem(KEY, JSON.stringify({ token: "short", savedAt: Date.now() }))
    expect(readPendingLink()).toBeNull()
    expect(localStorage.length + sessionStorage.length).toBe(0)
  })

  it("keeps each tab's own invite through a refresh, and a newer one replaces it there", () => {
    const [first, second] = [tab(), tab()]
    const [mine, theirs, newer] = [randomLinkToken(), randomLinkToken(), randomLinkToken()]
    first(() => savePendingLink(mine, true))
    second(() => savePendingLink(theirs, true))
    expect(first(readPendingLink)).toMatchObject({ token: mine, autoJoin: true })
    expect(second(readPendingLink)).toMatchObject({ token: theirs, autoJoin: true })
    first(() => savePendingLink(newer, false))
    expect(first(readPendingLink)).toMatchObject({ token: newer, autoJoin: false })
    expect(second(readPendingLink)?.token).toBe(theirs)
  })

  it("finishing leaves another tab's invite alone, and doesn't pick it up", () => {
    const [first, second, fresh] = [tab(), tab(), tab()]
    const [mine, theirs] = [randomLinkToken(), randomLinkToken()]
    first(() => savePendingLink(mine, true))
    second(() => savePendingLink(theirs, true))

    first(() => finishPendingLink(mine))
    expect(first(readPendingLink)).toBeNull()
    expect(second(readPendingLink)?.token).toBe(theirs)
    expect(fresh(readPendingLink)?.token).toBe(theirs)

    second(() => finishPendingLink(theirs))
    expect(fresh(readPendingLink)).toBeNull()
    expect(localStorage.getItem(KEY)).toBeNull()
    // An invite opened in a tab that finished one works as usual, even one finished before.
    first(() => savePendingLink(theirs, false, Date.now() + 1))
    expect(first(readPendingLink)?.token).toBe(theirs)
  })

  it("keeps a tab's invite when the other tab finishes first", () => {
    const [first, second] = [tab(), tab()]
    const [mine, theirs] = [randomLinkToken(), randomLinkToken()]
    first(() => savePendingLink(mine, true))
    second(() => savePendingLink(theirs, true))
    second(() => finishPendingLink(theirs))
    expect(localStorage.getItem(KEY)).toBeNull()
    expect(first(readPendingLink)).toMatchObject({ token: mine, autoJoin: true })
  })

  it("falls back to the shared invite in a tab without one, and finishes it for both", () => {
    const [first, second, third] = [tab(), tab(), tab()]
    const [token, another] = [randomLinkToken(), randomLinkToken()]
    first(() => savePendingLink(token, true))
    expect(second(readPendingLink)).toMatchObject({ token, autoJoin: true })
    second(() => finishPendingLink(token))
    expect(localStorage.getItem(KEY)).toBeNull()
    // Nobody who signs in later in the first tab joins with it, nor with a third tab's invite.
    third(() => savePendingLink(another, true))
    expect(first(readPendingLink)).toBeNull()
    expect(first(readPendingLink)).toBeNull()
    expect(third(readPendingLink)?.token).toBe(another)
  })

  it("remembers finished invites for a week, and survives a broken list", () => {
    const [older, newer] = [randomLinkToken(), randomLinkToken()]
    const now = Date.now()
    finishPendingLink(older, now - 8 * DAY)
    finishPendingLink(newer, now)
    const list = () => localStorage.getItem("dirtyduty.finished-household-links")!
    expect(JSON.parse(list())).toEqual([{ token: newer, at: now }])
    for (const broken of ["{broken", "7", "[null, 1]"]) {
      localStorage.setItem("dirtyduty.finished-household-links", broken)
      savePendingLink(older, true, now)
      expect(readPendingLink(now)?.token).toBe(older)
      finishPendingLink(older, now)
      expect(JSON.parse(list())).toEqual([{ token: older, at: now }])
    }
  })

  it("never keeps an older invite when this tab's copy can't be saved", () => {
    const [older, newer] = [randomLinkToken(), randomLinkToken()]
    savePendingLink(older, true)
    const setItem = Storage.prototype.setItem
    vi.spyOn(Storage.prototype, "setItem").mockImplementation(function (this: Storage, ...item) {
      if (this === sessionStorage) throw new DOMException("full", "QuotaExceededError")
      setItem.apply(this, item)
    })
    savePendingLink(newer, false)
    expect(readPendingLink()?.token).toBe(newer)
  })

  it("does nothing, quietly, without storage", () => {
    for (const method of ["getItem", "setItem", "removeItem"] as const) {
      vi.spyOn(Storage.prototype, method).mockImplementation(() => {
        throw new DOMException("denied", "SecurityError")
      })
    }
    const token = randomLinkToken()
    savePendingLink(token, true)
    expect(readPendingLink()).toBeNull()
    finishPendingLink(token)
  })
})
