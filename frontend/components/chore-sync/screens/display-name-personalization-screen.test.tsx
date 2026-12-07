// @vitest-environment jsdom

import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { ApiError } from "@/lib/auth/api"
import { DisplayNamePersonalizationScreen } from "./display-name-personalization-screen"

const mocks = vi.hoisted(() => ({
  navigate: vi.fn(),
  completeDisplayNamePersonalization: vi.fn(),
  update: vi.fn(),
  complete: vi.fn(),
  user: {
    userId: "user-1",
    displayName: "Signup Name",
  },
}))

vi.mock("@/lib/auth/auth-context", () => ({
  useAuth: () => ({
    user: mocks.user,
    completeDisplayNamePersonalization: mocks.completeDisplayNamePersonalization,
  }),
}))

vi.mock("@/lib/chore-sync/store", () => ({
  useChoreSync: () => ({ redirect: mocks.navigate }),
}))

vi.mock("@/lib/profile/api", () => ({
  profileApi: {
    update: mocks.update,
    completeDisplayNamePersonalization: mocks.complete,
  },
}))

describe("DisplayNamePersonalizationScreen", () => {
  beforeEach(() => {
    vi.resetAllMocks()
    mocks.user.displayName = "Signup Name"
  })

  afterEach(() => cleanup())

  it("prefills and saves a trimmed personalized name through the profile API", async () => {
    mocks.update.mockResolvedValue({ displayName: "Sam" })
    render(<DisplayNamePersonalizationScreen />)

    const input = screen.getByRole("textbox", { name: "Display name" }) as HTMLInputElement
    expect(input.value).toBe("Signup Name")
    fireEvent.change(input, { target: { value: "  Sam  " } })
    fireEvent.click(screen.getByRole("button", { name: "Continue" }))

    await waitFor(() => {
      expect(mocks.update).toHaveBeenCalledWith({ displayName: "Sam" })
      expect(mocks.completeDisplayNamePersonalization).toHaveBeenCalledWith("Sam")
      expect(mocks.navigate).toHaveBeenCalledWith("welcome")
    })
    expect(mocks.complete).not.toHaveBeenCalled()
  })

  it("asks housemates for the name and offers no second way to skip it", () => {
    render(<DisplayNamePersonalizationScreen />)
    expect(screen.getByRole("heading", { level: 1 }).textContent).toBe(
      "What should your housemates call you?",
    )
    expect(screen.queryByText(/roommates/i)).toBeNull()
    expect(screen.queryByRole("button", { name: "Use my existing name" })).toBeNull()
  })

  it("needs at least two characters, like registration", () => {
    render(<DisplayNamePersonalizationScreen />)
    const input = screen.getByRole("textbox", { name: "Display name" })
    const button = () => screen.getByRole("button", { name: "Continue" }) as HTMLButtonElement

    fireEvent.change(input, { target: { value: " A " } })
    expect(button().disabled).toBe(true)
    fireEvent.submit(input.closest("form")!)
    expect(mocks.update).not.toHaveBeenCalled()
    expect(screen.getByRole("alert").textContent).toBe(
      "Display name must be between 2 and 100 characters.",
    )

    fireEvent.change(input, { target: { value: "Al" } })
    expect(button().disabled).toBe(false)
  })

  it("blocks an empty name and reports a failed save while allowing retry", async () => {
    mocks.update.mockRejectedValueOnce(new ApiError("Display name is required.", 400, "validation"))
    render(<DisplayNamePersonalizationScreen />)
    const input = screen.getByRole("textbox", { name: "Display name" })

    fireEvent.change(input, { target: { value: "   " } })
    expect((screen.getByRole("button", { name: "Continue" }) as HTMLButtonElement).disabled).toBe(
      true,
    )
    fireEvent.change(input, { target: { value: "Sam" } })
    fireEvent.click(screen.getByRole("button", { name: "Continue" }))
    expect((await screen.findByRole("alert")).textContent).toContain("Display name is required.")
    expect(mocks.navigate).not.toHaveBeenCalled()
  })

  it("prevents duplicate submissions while a save is pending", async () => {
    let resolveUpdate!: (profile: { displayName: string }) => void
    mocks.update.mockReturnValueOnce(
      new Promise((resolve) => {
        resolveUpdate = resolve
      }),
    )
    render(<DisplayNamePersonalizationScreen />)
    fireEvent.change(screen.getByRole("textbox", { name: "Display name" }), {
      target: { value: "Sam" },
    })
    const continueButton = screen.getByRole("button", { name: "Continue" })
    fireEvent.click(continueButton)
    fireEvent.click(continueButton)
    expect(mocks.update).toHaveBeenCalledOnce()

    resolveUpdate({ displayName: "Sam" })
    await waitFor(() => expect(mocks.navigate).toHaveBeenCalledWith("welcome"))
  })
})
