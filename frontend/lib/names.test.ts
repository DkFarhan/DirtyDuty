import { describe, expect, it } from "vitest"
import { firstName, joinFirstNames, memberInitials } from "./names"

describe("first names", () => {
  it("takes the first word of a display name", () => {
    expect(firstName("Maya Member")).toBe("Maya")
    expect(firstName("  Ben 🧹 Member ")).toBe("Ben")
    expect(firstName("Olivia")).toBe("Olivia")
    expect(firstName("   ")).toBe("Someone")
    expect(firstName(null)).toBe("Someone")
    // The backend's label for someone who left stays whole.
    expect(firstName("Former member")).toBe("Former member")
  })

  it("joins first names in a sentence", () => {
    expect(joinFirstNames(["Maya Member"])).toBe("Maya")
    expect(joinFirstNames(["Maya Member", "Ben Member"])).toBe("Maya and Ben")
    expect(joinFirstNames(["Maya Member", "Ben Member", "Adam Admin"])).toBe("Maya, Ben and Adam")
    expect(joinFirstNames([])).toBe("")
  })
})

describe("memberInitials (F63)", () => {
  it("uses one letter unless someone shares it", () => {
    const initials = memberInitials([
      { userId: "1", displayName: "Maya Sato" },
      { userId: "2", displayName: "Mo" },
      { userId: "3", displayName: "Ben 🧹 Member" },
      { userId: "4", displayName: "adam" },
    ])
    expect(Object.fromEntries(initials)).toEqual({ "1": "MS", "2": "Mo", "3": "B", "4": "A" })
  })

  it("uses the first two letters when first and last initials clash too", () => {
    const initials = memberInitials([
      { userId: "maya", displayName: "Maya Member" },
      { userId: "mia", displayName: "Mia Moss" },
      { userId: "max", displayName: "Max Stone" },
    ])
    expect(Object.fromEntries(initials)).toEqual({ maya: "Ma", mia: "Mi", max: "MS" })
  })

  it("takes letters by code point, so astral letters stay whole", () => {
    const initials = memberInitials([
      { userId: "maya", displayName: "Maya 𠮷田" },
      { userId: "mia", displayName: "Mia Moss" },
      { userId: "yo", displayName: "𠮷田 Yo" },
    ])
    expect(Object.fromEntries(initials)).toEqual({ maya: "M𠮷", mia: "MM", yo: "𠮷" })
  })
})
