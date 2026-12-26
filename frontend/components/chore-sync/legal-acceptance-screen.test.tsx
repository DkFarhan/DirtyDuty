// @vitest-environment jsdom

import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { getLegalDocumentUrl } from "@/lib/chore-sync/legal-navigation"
import { forgetAgeRefusal, rememberAgeRefusal } from "@/lib/auth/age-refusal"
import { ApiError, api } from "@/lib/auth/api"
import { LegalAcceptanceScreen } from "./screens/legal-acceptance-screen"

const baseUser = {
  userId: "user-1",
  email: "user@example.com",
  hasPassword: true,
  authProviders: ["PASSWORD"],
  legalAcceptanceRequired: true,
  ageConfirmationRequired: true,
  ageRefused: false,
  signUpUnfinished: false,
  ownedHouseholds: [] as { id: string; name: string }[],
}

const mocks = vi.hoisted(() => ({
  user: {} as Record<string, unknown>,
  ownedNow: null as unknown[] | null,
  completeLegalAcceptance: vi.fn(),
  deleteAccount: vi.fn(),
  logout: vi.fn(),
  navigate: vi.fn(),
  resetUserData: vi.fn(),
}))

vi.mock("@/lib/auth/auth-context", () => ({
  useAuth: () => ({
    user: mocks.user,
    features: { google: true },
    completeLegalAcceptance: mocks.completeLegalAcceptance,
    deleteAccount: mocks.deleteAccount,
    logout: mocks.logout,
  }),
}))

vi.mock("@/lib/chore-sync/store", () => ({
  useChoreSync: () => ({
    navigate: mocks.navigate,
    redirect: mocks.navigate,
    resetUserData: mocks.resetUserData,
    clearAccountDeletion: vi.fn(),
  }),
}))

vi.mock("@/lib/notifications/push", () => ({
  removeBrowserPushSubscription: async () => null,
}))

const REFUSAL =
  "You can't create a DirtyDuty account right now. DirtyDuty is for people aged 13 and over."

function answer({ month = "6", year = "1990", accept = true } = {}) {
  fireEvent.change(screen.getByLabelText("Month"), { target: { value: month } })
  fireEvent.change(screen.getByLabelText("Year"), { target: { value: year } })
  if (accept) fireEvent.click(screen.getByRole("checkbox"))
  fireEvent.click(screen.getByRole("button", { name: "Continue" }))
}

async function openDelete() {
  fireEvent.click(screen.getByRole("button", { name: "Delete my account" }))
  return screen.findByRole("region", { name: "Before you continue" })
}

describe("LegalAcceptanceScreen", () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.stubEnv("NEXT_PUBLIC_SUPPORT_EMAIL", "support@dirtyduty.test")
    mocks.user = { ...baseUser }
    mocks.ownedNow = null
    vi.spyOn(api, "get").mockImplementation(
      async () =>
        ({ ...mocks.user, ownedHouseholds: mocks.ownedNow ?? mocks.user.ownedHouseholds }) as never,
    )
    mocks.completeLegalAcceptance.mockResolvedValue(undefined)
    mocks.logout.mockResolvedValue(undefined)
    forgetAgeRefusal()
  })

  afterEach(() => {
    cleanup()
    vi.unstubAllEnvs()
  })

  it("opens both policies in the same tab with the acceptance screen as return target", () => {
    render(<LegalAcceptanceScreen />)

    const logo = document.querySelector(".auth-logo-surface.auth-logo-theme-aware")
    expect(logo?.querySelector(".auth-logo-theme-light")).toBeTruthy()
    expect(logo?.querySelector(".auth-logo-theme-dark")).toBeTruthy()
    expect(screen.getAllByRole("img", { name: "DirtyDuty" })).toHaveLength(1)
    expect(screen.getByRole("link", { name: /Terms of Service/ }).getAttribute("href")).toBe(
      getLegalDocumentUrl("/terms", "legal-acceptance"),
    )
    expect(screen.getByRole("link", { name: /Privacy Policy/ }).getAttribute("href")).toBe(
      getLegalDocumentUrl("/privacy", "legal-acceptance"),
    )
    expect(screen.getByRole("link", { name: /Privacy Policy/ }).getAttribute("target")).toBeNull()
  })

  it("needs both answers, then saves them together and leaves people where they were", async () => {
    render(<LegalAcceptanceScreen />)
    expect(document.body.textContent).not.toMatch(/\b13\b/)
    expect(document.body.textContent).toContain(
      "DirtyDuty's Terms of Service and Privacy Policy have been updated or need your acknowledgement. Please review both to continue using your account.",
    )

    fireEvent.click(screen.getByRole("button", { name: "Continue" }))
    expect(screen.getByText("Choose the month and year you were born.")).toBeTruthy()
    expect(screen.getByRole("alert").textContent).toContain("Terms of Service")
    await waitFor(() => expect(document.activeElement).toBe(screen.getByLabelText("Month")))
    expect(mocks.completeLegalAcceptance).not.toHaveBeenCalled()

    answer()
    await waitFor(() =>
      expect(mocks.completeLegalAcceptance).toHaveBeenCalledWith({ month: 6, year: 1990 }),
    )
    // The app goes on to whatever this screen was covering, such as an invite link.
    expect(mocks.navigate).not.toHaveBeenCalled()
  })

  it("asks only for the terms once the age check is done", async () => {
    mocks.user = { ...baseUser, ageConfirmationRequired: false }
    render(<LegalAcceptanceScreen />)
    expect(screen.queryByText("When were you born?")).toBeNull()
    expect(
      screen.getByText(
        "We’ve updated our Privacy Policy. DirtyDuty now uses Cloudflare to protect the app, so your traffic will pass through it. Please review it to continue.",
      ),
    ).toBeTruthy()
    fireEvent.click(screen.getByRole("checkbox"))
    fireEvent.click(screen.getByRole("button", { name: "Continue" }))
    await waitFor(() => expect(mocks.completeLegalAcceptance).toHaveBeenCalledWith(undefined))
  })

  it("sends a refused new account to the sign-up screen, which says why", async () => {
    mocks.completeLegalAcceptance.mockRejectedValueOnce(
      new ApiError(REFUSAL, 403, "forbidden", { error: "AGE_REQUIREMENT" }),
    )
    render(<LegalAcceptanceScreen />)
    answer({ year: "2020" })
    await waitFor(() => expect(mocks.navigate).toHaveBeenCalledWith("register"))
    expect(mocks.resetUserData).toHaveBeenCalledOnce()
  })

  it("doesn't ask a new account again after a refusal in this browser session", () => {
    rememberAgeRefusal()
    mocks.user = { ...baseUser, signUpUnfinished: true }
    render(<LegalAcceptanceScreen />)
    expect(screen.getByText(REFUSAL)).toBeTruthy()
    expect(screen.queryByText("When were you born?")).toBeNull()
    expect(screen.getByRole("button", { name: "Sign out" })).toBeTruthy()
  })

  it("still asks an existing account in that browser session", () => {
    rememberAgeRefusal()
    render(<LegalAcceptanceScreen />)
    expect(screen.getByText("When were you born?")).toBeTruthy()
  })

  it("locks a refused account: what happens, whom to write to, delete and sign out", () => {
    mocks.user = { ...baseUser, ageRefused: true }
    render(<LegalAcceptanceScreen />)

    expect(screen.getByText("DirtyDuty is for people aged 13 and over.")).toBeTruthy()
    expect(document.body.textContent).not.toContain("You can't create a DirtyDuty account")
    expect(screen.getByText("Your account will be deleted after 30 days.")).toBeTruthy()
    expect(document.body.textContent).toContain(
      "If this was a mistake, write to support@dirtyduty.test.",
    )
    expect(screen.queryByText("When were you born?")).toBeNull()
    expect(screen.queryByRole("button", { name: "Continue" })).toBeNull()
    expect(screen.getByRole("button", { name: "Delete my account" })).toBeTruthy()
    expect(screen.getByRole("button", { name: "Sign out" })).toBeTruthy()
  })

  it("tells a refused owner to write to support, also without an address set", () => {
    vi.stubEnv("NEXT_PUBLIC_SUPPORT_EMAIL", "")
    mocks.user = { ...baseUser, ageRefused: true, ownedHouseholds: [{ id: "h", name: "Home" }] }
    render(<LegalAcceptanceScreen />)
    expect(document.body.textContent).toContain(
      "You own a household, so please contact support to arrange that.",
    )
    expect(document.body.textContent).toContain("If this was a mistake, contact support.")
  })

  it.each([
    ["the review screen", false],
    ["a locked account", true],
  ])("deletes a password account from %s", async (_name, ageRefused) => {
    mocks.user = { ...baseUser, ageRefused }
    mocks.deleteAccount.mockResolvedValue(undefined)
    const secret = `pw-${crypto.randomUUID()}`
    render(<LegalAcceptanceScreen />)
    await openDelete()

    fireEvent.click(
      await screen.findByLabelText("I understand that deleting my account is permanent."),
    )
    fireEvent.click(
      within(document.getElementById("personal-data-heading")!.parentElement!).getByRole("button", {
        name: "Continue",
      }),
    )
    fireEvent.change(screen.getByLabelText("Account email"), {
      target: { value: "user@example.com" },
    })
    fireEvent.change(screen.getByLabelText("Current password"), { target: { value: secret } })
    fireEvent.click(screen.getByRole("button", { name: "Review account deletion" }))
    fireEvent.click(await screen.findByRole("button", { name: "Permanently delete account" }))

    await waitFor(() =>
      expect(mocks.deleteAccount).toHaveBeenCalledWith(secret, "user@example.com"),
    )
    await waitFor(() => expect(mocks.navigate).toHaveBeenCalledWith("login"))
  })

  it("lets a Google account confirm with Google instead of a password", async () => {
    mocks.user = { ...baseUser, hasPassword: false, authProviders: ["GOOGLE"] }
    render(<LegalAcceptanceScreen />)
    await openDelete()
    fireEvent.click(
      await screen.findByLabelText("I understand that deleting my account is permanent."),
    )
    fireEvent.click(screen.getByRole("button", { name: "Continue" }))
    expect(screen.queryByLabelText("Current password")).toBeNull()
    expect(
      screen.getByRole("button", { name: /Reauthenticate with Google, then retry/ }),
    ).toBeTruthy()
  })

  it("explains transfer or delete to an owner, with support as the way to do it", async () => {
    mocks.user = { ...baseUser, ownedHouseholds: [{ id: "h", name: "Maple House" }] }
    render(<LegalAcceptanceScreen />)
    const region = await openDelete()
    expect(await within(region).findByText("Maple House")).toBeTruthy()
    expect(region.textContent).toContain(
      "To transfer or delete a household without continuing, write to support@dirtyduty.test.",
    )
    expect(
      screen.queryByLabelText("I understand that deleting my account is permanent."),
    ).toBeNull()
  })

  it("asks for the households they own now, so a transfer by support counts at once", async () => {
    mocks.user = { ...baseUser, ownedHouseholds: [{ id: "h", name: "Maple House" }] }
    mocks.ownedNow = []
    render(<LegalAcceptanceScreen />)
    await openDelete()
    expect(
      await screen.findByLabelText("I understand that deleting my account is permanent."),
    ).toBeTruthy()
  })

  it("allows users to sign out from the required-acceptance screen", async () => {
    render(<LegalAcceptanceScreen />)

    fireEvent.click(screen.getByRole("button", { name: "Sign out" }))

    await waitFor(() => {
      expect(mocks.logout).toHaveBeenCalledOnce()
      expect(mocks.resetUserData).toHaveBeenCalledOnce()
      expect(mocks.navigate).toHaveBeenCalledWith("login")
    })
  })
})
