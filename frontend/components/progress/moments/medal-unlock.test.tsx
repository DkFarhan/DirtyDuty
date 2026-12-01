// @vitest-environment jsdom

import { cleanup, render, screen } from "@testing-library/react"
import { afterEach, describe, expect, it, vi } from "vitest"
import { medalTierLabel } from "@/lib/progress/medals"
import { MedalUnlock } from "./medal-unlock"
import { MEDAL_AWARD_PREVIEW, MEDAL_PREVIEW } from "./moment-preview-fixtures"

afterEach(cleanup)

describe("medal tier chip", () => {
  it("counts wins for a one-tier award instead of saying Tier 1 of 1", () => {
    render(<MedalUnlock {...MEDAL_AWARD_PREVIEW} inertSelector="" onClose={vi.fn()} />)
    expect(screen.getByText("Won 2 times")).toBeTruthy()
    expect(screen.queryByText(/Tier 1 of 1/)).toBeNull()
  })

  it("keeps Tier t of max for a medal with a ladder", () => {
    render(<MedalUnlock {...MEDAL_PREVIEW} inertSelector="" onClose={vi.fn()} />)
    expect(screen.getByText("Tier 2 of 3")).toBeTruthy()
  })

  it("words single wins, unwon awards and older payloads without a count", () => {
    expect(medalTierLabel({ tier: 1, maxTier: 1, count: 1 })).toBe("Won 1 time")
    expect(medalTierLabel({ tier: 1, maxTier: 1 })).toBe("Won 1 time")
    expect(medalTierLabel({ tier: 0, maxTier: 1, count: 0 })).toBe("Not won yet")
  })
})
