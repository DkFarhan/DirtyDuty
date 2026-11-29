import { afterEach, describe, expect, it, vi } from "vitest"
import { haptic } from "./motion"

function stubReducedMotion(matches: boolean) {
  vi.stubGlobal("window", {
    matchMedia: () => ({ matches, addEventListener() {}, removeEventListener() {} }),
  })
}

afterEach(() => {
  vi.unstubAllGlobals()
})

describe("haptic", () => {
  it("is a silent no-op when navigator.vibrate is missing (iOS)", () => {
    vi.stubGlobal("navigator", {})
    stubReducedMotion(false)

    expect(() => haptic("success")).not.toThrow()
  })

  it("does not vibrate when reduced motion is on", () => {
    const vibrate = vi.fn()
    vi.stubGlobal("navigator", { vibrate })
    stubReducedMotion(true)

    haptic("strong")

    expect(vibrate).not.toHaveBeenCalled()
  })

  it("vibrates with the pattern for the kind otherwise", () => {
    const vibrate = vi.fn()
    vi.stubGlobal("navigator", { vibrate })
    stubReducedMotion(false)

    haptic("success")

    expect(vibrate).toHaveBeenCalledWith([12, 40, 18])
  })
})
