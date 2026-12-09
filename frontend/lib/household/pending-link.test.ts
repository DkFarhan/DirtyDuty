// @vitest-environment jsdom

import { beforeEach, describe, expect, it } from "vitest"
import { clearPendingLink, parseJoinInput, readPendingLink, savePendingLink } from "./pending-link"

/** Shaped like a server token (43 base64url characters); generated, never a literal. */
function randomLinkToken() {
  const bytes = crypto.getRandomValues(new Uint8Array(32))
  return btoa(String.fromCharCode(...bytes))
    .replace(/\+/g, "-")
    .replace(/\//g, "_")
    .replace(/=+$/, "")
}

beforeEach(() => localStorage.clear())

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
    expect(readPendingLink(now + 6 * 24 * 60 * 60 * 1000)).toEqual({
      token,
      autoJoin: true,
      savedAt: now,
    })
    expect(readPendingLink(now + 8 * 24 * 60 * 60 * 1000)).toBeNull()
    expect(localStorage.length).toBe(0)
  })

  it("ignores anything that isn't a link token", () => {
    savePendingLink("not a token", true)
    expect(readPendingLink()).toBeNull()
    localStorage.setItem("dirtyduty.pending-household-link", "{broken")
    expect(readPendingLink()).toBeNull()
    clearPendingLink()
    expect(localStorage.length).toBe(0)
  })
})
