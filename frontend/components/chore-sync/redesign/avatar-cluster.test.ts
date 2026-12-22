import { describe, expect, it } from "vitest"
import { freshInitials } from "./avatar-cluster"

describe("freshInitials", () => {
  it("keeps the household's initials while they match the face", () => {
    expect(freshInitials("Ma", "M")).toBe("Ma")
    expect(freshInitials(null, "M")).toBe("M")
  })

  it("falls back to the face's own letter after a rename", () => {
    // Read as "Maya Member" (Ma), since renamed to Zoe.
    expect(freshInitials("Ma", "Z")).toBe("Z")
  })
})
