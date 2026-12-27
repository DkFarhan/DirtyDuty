import { describe, expect, it } from "vitest"
import type { Screen } from "@/lib/chore-sync/types"
import { addressFor } from "./app-address"

describe("addressFor", () => {
  it.each<[Screen, string, string | undefined]>([
    // Sign-in is at /login, wherever the person was; an alert's target survives it.
    ["login", "/", "/login"],
    ["login", "/?assignmentId=a1&source=app", "/login?assignmentId=a1"],
    ["login", "/join", "/login"],
    ["login", "/join/abc", "/login"],
    ["login", "/reset-password", "/login"],
    ["login", "/login", undefined],
    ["register", "/login", "/join"],
    ["register", "/join/abc", undefined],
    ["forgot-password", "/reset-password", "/login"],
    ["forgot-password", "/", undefined],
    // Signed in: everything else is at "/".
    ["welcome", "/login?assignmentId=a1", "/?assignmentId=a1"],
    ["verify-email", "/join", "/"],
    ["dashboard", "/", undefined],
    // An invite is left only once it's done with.
    ["welcome", "/join/abc", undefined],
    ["join-link", "/join", undefined],
  ])("%s at %s goes to %s", (screen, from, to) => {
    expect(addressFor(screen, new URL(from, "http://localhost"))).toBe(to)
  })
})
