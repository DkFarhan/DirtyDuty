// @vitest-environment jsdom

import { cleanup, render, screen } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"

const mocks = vi.hoisted(() => ({
  navigate: vi.fn(),
  clearAccountDeletion: vi.fn(),
  resetUserData: vi.fn(),
  logout: vi.fn(),
  completeLegalAcceptance: vi.fn(),
  create: vi.fn(),
  queueCreatedHouseholdInvite: vi.fn(),
  join: vi.fn(),
  refresh: vi.fn(),
}))

vi.mock("@/lib/chore-sync/store", () => ({
  useChoreSync: () => ({
    navigate: mocks.navigate,
    redirect: mocks.navigate,
    clearAccountDeletion: mocks.clearAccountDeletion,
    resetUserData: mocks.resetUserData,
  }),
}))

vi.mock("@/lib/auth/auth-context", () => ({
  useAuth: () => ({
    user: { userId: "u1", displayName: "Sam" },
    logout: mocks.logout,
    completeLegalAcceptance: mocks.completeLegalAcceptance,
    completeDisplayNamePersonalization: vi.fn(),
  }),
}))

vi.mock("@/lib/household/household-context", () => ({
  useHouseholds: () => ({
    create: mocks.create,
    queueCreatedHouseholdInvite: mocks.queueCreatedHouseholdInvite,
    join: mocks.join,
    refresh: mocks.refresh,
  }),
}))

import { BRAND_TAGLINE } from "@/components/brand/brand-header"
import { CreateHouseholdScreen } from "./create-household-screen"
import { DisplayNamePersonalizationScreen } from "./display-name-personalization-screen"
import { JoinHouseholdScreen } from "./join-household-screen"
import { LegalAcceptanceScreen } from "./legal-acceptance-screen"
import { WelcomeScreen } from "./welcome-screen"

describe("setup screen brand header", () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.logout.mockResolvedValue(undefined)
    mocks.completeLegalAcceptance.mockResolvedValue(undefined)
  })

  afterEach(() => cleanup())

  it.each([
    ["Welcome", WelcomeScreen],
    ["Create household", CreateHouseholdScreen],
    ["Join household", JoinHouseholdScreen],
  ])("uses the light and Sea-Glass logo variants on %s", (_name, Screen) => {
    render(<Screen />)

    const logo = document.querySelector(".auth-logo-surface.auth-logo-theme-aware")
    expect(logo?.querySelector(".auth-logo-theme-light")).toBeTruthy()
    expect(logo?.querySelector(".auth-logo-theme-dark")).toBeTruthy()
    expect(screen.getAllByRole("img", { name: "DirtyDuty" })).toHaveLength(1)
  })

  it.each([
    ["Welcome", WelcomeScreen, null, "Sign out"],
    ["Create household", CreateHouseholdScreen, "Back", null],
    ["Join household", JoinHouseholdScreen, "Back", null],
    ["Legal acceptance", LegalAcceptanceScreen, null, null],
    ["Name", DisplayNamePersonalizationScreen, null, null],
  ] as const)(
    "puts %s under the one shared brand header, without the tagline",
    (_name, Screen, startControl, endControl) => {
      render(<Screen />)

      const headers = document.querySelectorAll("[data-brand-header]")
      expect(headers).toHaveLength(1)
      const header = headers[0] as HTMLElement
      expect(header.querySelector('img[alt="DirtyDuty"]')).toBeTruthy()
      expect(screen.queryByText(BRAND_TAGLINE)).toBeNull()
      // The screen's own controls sit in the header row: Back on the left, Sign out on the right.
      const [startSlot, endSlot] = Array.from(header.firstElementChild?.children ?? [])
      expect(startSlot.querySelector("button")?.textContent ?? null).toBe(startControl)
      expect(endSlot.querySelector("button")?.textContent ?? null).toBe(endControl)
    },
  )
})
