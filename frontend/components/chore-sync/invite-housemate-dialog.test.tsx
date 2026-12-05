// @vitest-environment jsdom

import { cleanup, fireEvent, render, screen } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { ApiError } from "@/lib/auth/api"
import { householdApi, type Household } from "@/lib/household/api"
import { InviteHousemateDialog } from "./invite-housemate-dialog"

vi.mock("@/lib/household/api", () => ({
  householdApi: {
    inviteLink: vi.fn(),
    resetInviteLink: vi.fn(),
  },
}))

const owner: Household = {
  id: "household-one",
  name: "1501",
  timezone: "UTC",
  currentUserRole: "OWNER",
  createdAt: "2026-10-01T12:00:00Z",
}
const member: Household = { ...owner, currentUserRole: "MEMBER" }

/** Shaped like a server token (43 base64url characters); generated, never a literal. */
function randomLinkToken() {
  const bytes = crypto.getRandomValues(new Uint8Array(32))
  return btoa(String.fromCharCode(...bytes))
    .replace(/\+/g, "-")
    .replace(/\//g, "_")
    .replace(/=+$/, "")
}

function linkFor(token: string) {
  return { url: `https://elsewhere.example/join/${token}`, token }
}

function stubNavigator(value: Partial<Navigator>) {
  for (const [key, entry] of Object.entries(value)) {
    Object.defineProperty(navigator, key, { configurable: true, value: entry })
  }
}

afterEach(() => {
  cleanup()
  stubNavigator({ share: undefined, clipboard: undefined } as unknown as Partial<Navigator>)
})

beforeEach(() => {
  vi.clearAllMocks()
})

describe("household invite link sheet", () => {
  it("retries after a load error and copies the link on this app's origin", async () => {
    const token = randomLinkToken()
    const writeText = vi.fn().mockResolvedValue(undefined)
    stubNavigator({ clipboard: { writeText } as unknown as Clipboard })
    vi.mocked(householdApi.inviteLink)
      .mockRejectedValueOnce(new ApiError("Service unavailable.", 503, "server"))
      .mockResolvedValueOnce(linkFor(token))

    render(<InviteHousemateDialog household={member} onOpenChange={vi.fn()} open theme="light" />)

    expect((await screen.findByRole("alert")).textContent).toContain(
      "Couldn’t load the invite link.",
    )
    fireEvent.click(screen.getByRole("button", { name: "Try again" }))

    const expected = `${window.location.origin}/join/${token}`
    expect(await screen.findByText(expected.replace(/^https?:\/\//, ""))).toBeTruthy()
    expect(screen.getByText("Anyone with this link can join 1501.")).toBeTruthy()
    expect(screen.queryByRole("button", { name: /Reset link/ })).toBeNull()

    fireEvent.click(screen.getByRole("button", { name: "Copy invite link" }))
    expect(await screen.findByRole("button", { name: "Invite link copied" })).toBeTruthy()
    expect(screen.getByText("Link copied. Paste it anywhere to share.")).toBeTruthy()
    expect(writeText).toHaveBeenCalledWith(expected)
  })

  it("shares with the system sheet and falls back to copying without one", async () => {
    const token = randomLinkToken()
    const share = vi.fn().mockResolvedValue(undefined)
    const writeText = vi.fn().mockResolvedValue(undefined)
    stubNavigator({ share, clipboard: { writeText } as unknown as Clipboard })
    vi.mocked(householdApi.inviteLink).mockResolvedValue(linkFor(token))

    render(<InviteHousemateDialog household={member} onOpenChange={vi.fn()} open theme="dark" />)
    fireEvent.click(await screen.findByRole("button", { name: /Share link/ }))
    await vi.waitFor(() =>
      expect(share).toHaveBeenCalledWith(
        expect.objectContaining({ url: `${window.location.origin}/join/${token}` }),
      ),
    )
    expect(writeText).not.toHaveBeenCalled()

    stubNavigator({ share: undefined } as unknown as Partial<Navigator>)
    fireEvent.click(screen.getByRole("button", { name: /Share link/ }))
    expect(await screen.findByRole("button", { name: "Invite link copied" })).toBeTruthy()
  })

  it("draws the QR code on the device and goes back to the link", async () => {
    vi.mocked(householdApi.inviteLink).mockResolvedValue(linkFor(randomLinkToken()))
    render(<InviteHousemateDialog household={member} onOpenChange={vi.fn()} open />)

    fireEvent.click(await screen.findByRole("button", { name: /Show QR code/ }))
    const qr = screen.getByRole("img", { name: "QR code for the 1501 invite link" })
    expect(qr.tagName.toLowerCase()).toBe("svg")
    expect(document.querySelector("img[src^='http']")).toBeNull()
    expect(screen.getByText("Point a phone camera at the code to open the invite.")).toBeTruthy()

    fireEvent.click(screen.getByRole("button", { name: /Show link/ }))
    expect(screen.getByRole("button", { name: "Copy invite link" })).toBeTruthy()
  })

  it("lets an owner reset the link only after confirming", async () => {
    const oldToken = randomLinkToken()
    const newToken = randomLinkToken()
    vi.mocked(householdApi.inviteLink).mockResolvedValue(linkFor(oldToken))
    vi.mocked(householdApi.resetInviteLink).mockResolvedValue(linkFor(newToken))
    render(<InviteHousemateDialog household={owner} onOpenChange={vi.fn()} open />)

    fireEvent.click(await screen.findByRole("button", { name: /Reset link/ }))
    expect(screen.getByRole("heading", { name: "Reset the invite link?" })).toBeTruthy()
    expect(householdApi.resetInviteLink).not.toHaveBeenCalled()

    fireEvent.click(screen.getByRole("button", { name: "Cancel" }))
    expect(screen.getByRole("heading", { name: "Invite a housemate." })).toBeTruthy()
    expect(householdApi.resetInviteLink).not.toHaveBeenCalled()

    fireEvent.click(screen.getByRole("button", { name: /Reset link/ }))
    fireEvent.click(
      screen
        .getAllByRole("button", { name: "Reset link" })
        .find((button) => button.className.includes("dangerButton"))!,
    )
    expect(await screen.findByText("New link ready. The old link no longer works.")).toBeTruthy()
    expect(householdApi.resetInviteLink).toHaveBeenCalledWith("household-one")
    expect(screen.getByText(new RegExp(`/join/${newToken}$`))).toBeTruthy()
  })
})
