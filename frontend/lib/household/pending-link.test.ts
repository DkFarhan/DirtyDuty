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
  it("treats a pasted household link as a link and anything else as a code", () => {
    const token = randomLinkToken()
    expect(parseJoinInput(`  https://app.example/join/${token}\n`)).toEqual({ kind: "link", token })
    expect(parseJoinInput(`app.example/join/${token}?utm=x`)).toEqual({ kind: "link", token })
    expect(parseJoinInput(" abCd12 ")).toEqual({ kind: "code", code: "abCd12" })
    expect(parseJoinInput("https://app.example/join/short")).toEqual({
      kind: "code",
      code: "https://app.example/join/short",
    })
    expect(parseJoinInput("   ")).toBeNull()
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
