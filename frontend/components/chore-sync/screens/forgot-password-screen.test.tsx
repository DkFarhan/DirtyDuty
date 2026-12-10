// @vitest-environment jsdom

import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { ApiError } from "@/lib/auth/api"

const mocks = vi.hoisted(() => ({
  navigate: vi.fn(),
  requestPasswordReset: vi.fn(),
  completeEmailVerificationRecovery: vi.fn(),
}))

vi.mock("@/lib/chore-sync/store", () => ({
  // redirect (replacing the history entry) shares the spy: the tests check where it goes.
  useChoreSync: () => ({ navigate: mocks.navigate, redirect: mocks.navigate }),
}))

vi.mock("@/lib/auth/auth-context", () => ({
  useAuth: () => ({
    requestPasswordReset: mocks.requestPasswordReset,
    completeEmailVerificationRecovery: mocks.completeEmailVerificationRecovery,
  }),
}))

import { clearAllAuthDrafts, handOffEmail } from "@/lib/auth/auth-draft"
import { ForgotPasswordScreen } from "./forgot-password-screen"

describe("forgot password screen", () => {
  beforeEach(() => {
    mocks.navigate.mockReset()
    mocks.requestPasswordReset.mockReset()
    mocks.completeEmailVerificationRecovery.mockReset()
    clearAllAuthDrafts()
  })

  afterEach(() => {
    cleanup()
    vi.useRealTimers()
  })

  it("submits the email and replaces the form with a generic confirmation", async () => {
    mocks.requestPasswordReset.mockResolvedValueOnce(undefined)
    render(<ForgotPasswordScreen />)
    const brand = screen.getByRole("banner")
    expect(brand.hasAttribute("data-brand-header")).toBe(true)
    expect(brand.querySelector('img[alt="DirtyDuty"]')).toBeTruthy()
    // The tagline belongs to sign in and create account only.
    expect(brand.textContent).not.toContain("Keep your home running smoothly")
    fireEvent.change(screen.getByLabelText("Email"), { target: { value: "person@example.com" } })
    fireEvent.click(screen.getByRole("button", { name: "Send reset instructions" }))

    expect(await screen.findByRole("heading", { name: "Check your email" })).toBeTruthy()
    // Neutral: verified accounts get a link, unverified ones a 6-digit code, and it names both.
    expect(screen.getByRole("status").textContent).toBe(
      "If your account is eligible for recovery, we'll send instructions to this email.",
    )
    expect(screen.queryByText(/We’ve sent a link/)).toBeNull()
    const guidance = screen.getByText(/Most accounts get a reset link/).textContent ?? ""
    expect(guidance.replace(/\s+/g, " ")).toBe(
      "Check your inbox and spam folder. Most accounts get a reset link, which expires after 30 minutes. If your email isn't verified yet, you'll get a 6-digit code instead: enter it below within 10 minutes.",
    )
    expect(screen.queryByLabelText("Email")).toBeNull()
    expect(screen.getByRole("banner")).toBe(brand)
    expect(mocks.requestPasswordReset).toHaveBeenCalledWith("person@example.com")
  })

  it("reveals the pending-registration code form and completes recovery", async () => {
    mocks.requestPasswordReset.mockResolvedValueOnce(undefined)
    mocks.completeEmailVerificationRecovery.mockResolvedValueOnce({})
    render(<ForgotPasswordScreen initialEmail="pending@example.com" />)
    fireEvent.click(screen.getByRole("button", { name: "Send reset instructions" }))
    await screen.findByRole("heading", { name: "Check your email" })
    fireEvent.click(screen.getByRole("button", { name: "Received a recovery code?" }))
    expect(screen.getByRole("banner").hasAttribute("data-brand-header")).toBe(true)
    fireEvent.change(screen.getByLabelText("Six-digit recovery code"), {
      target: { value: "123456" },
    })
    fireEvent.change(screen.getByLabelText("New password"), {
      target: { value: "RecoveredPassword123!" },
    })
    fireEvent.change(screen.getByLabelText("Confirm new password"), {
      target: { value: "RecoveredPassword123!" },
    })
    fireEvent.click(screen.getByRole("button", { name: "Verify code and continue" }))

    await waitFor(() =>
      expect(mocks.completeEmailVerificationRecovery).toHaveBeenCalledWith({
        email: "pending@example.com",
        code: "123456",
        newPassword: "RecoveredPassword123!",
      }),
    )
    expect(mocks.navigate).toHaveBeenCalledWith("welcome")
  })

  it("keeps the recovery code form available after a completion failure for retry", async () => {
    mocks.requestPasswordReset.mockResolvedValueOnce(undefined)
    mocks.completeEmailVerificationRecovery
      .mockRejectedValueOnce(new TypeError("offline"))
      .mockResolvedValueOnce({})
    render(<ForgotPasswordScreen initialEmail="pending@example.com" />)
    fireEvent.click(screen.getByRole("button", { name: "Send reset instructions" }))
    await screen.findByRole("heading", { name: "Check your email" })
    fireEvent.click(screen.getByRole("button", { name: "Received a recovery code?" }))
    fireEvent.change(screen.getByLabelText("Six-digit recovery code"), {
      target: { value: "123456" },
    })
    fireEvent.change(screen.getByLabelText("New password"), {
      target: { value: "RecoveredPassword123!" },
    })
    fireEvent.change(screen.getByLabelText("Confirm new password"), {
      target: { value: "RecoveredPassword123!" },
    })
    fireEvent.click(screen.getByRole("button", { name: "Verify code and continue" }))
    expect(await screen.findByRole("alert")).toBeTruthy()

    fireEvent.click(screen.getByRole("button", { name: "Verify code and continue" }))
    await waitFor(() => expect(mocks.navigate).toHaveBeenCalledWith("welcome"))
    expect(mocks.completeEmailVerificationRecovery).toHaveBeenCalledTimes(2)
  })

  it("requires matching 12-to-128-character recovery passwords before submission", async () => {
    mocks.requestPasswordReset.mockResolvedValueOnce(undefined)
    render(<ForgotPasswordScreen initialEmail="pending@example.com" />)
    fireEvent.click(screen.getByRole("button", { name: "Send reset instructions" }))
    await screen.findByRole("heading", { name: "Check your email" })
    fireEvent.click(screen.getByRole("button", { name: "Received a recovery code?" }))
    fireEvent.change(screen.getByLabelText("Six-digit recovery code"), {
      target: { value: "123456" },
    })
    fireEvent.change(screen.getByLabelText("New password"), {
      target: { value: "RecoveredPassword123!" },
    })
    fireEvent.change(screen.getByLabelText("Confirm new password"), {
      target: { value: "DifferentPassword123!" },
    })

    fireEvent.click(screen.getByRole("button", { name: "Verify code and continue" }))
    expect((await screen.findByRole("alert")).textContent).toBe("Passwords do not match.")
    expect(mocks.completeEmailVerificationRecovery).not.toHaveBeenCalled()
  })

  it("shows the same-password recovery error and keeps the code available for retry", async () => {
    mocks.requestPasswordReset.mockResolvedValueOnce(undefined)
    mocks.completeEmailVerificationRecovery
      .mockRejectedValueOnce(
        new ApiError(
          "Your new password must be different from your current password.",
          400,
          "validation",
        ),
      )
      .mockResolvedValueOnce({})
    render(<ForgotPasswordScreen initialEmail="pending@example.com" />)
    fireEvent.click(screen.getByRole("button", { name: "Send reset instructions" }))
    await screen.findByRole("heading", { name: "Check your email" })
    fireEvent.click(screen.getByRole("button", { name: "Received a recovery code?" }))
    fireEvent.change(screen.getByLabelText("Six-digit recovery code"), {
      target: { value: "123456" },
    })
    fireEvent.change(screen.getByLabelText("New password"), {
      target: { value: "OriginalPassword123!" },
    })
    fireEvent.change(screen.getByLabelText("Confirm new password"), {
      target: { value: "OriginalPassword123!" },
    })
    fireEvent.click(screen.getByRole("button", { name: "Verify code and continue" }))

    expect((await screen.findByRole("alert")).textContent).toBe(
      "Your new password must be different from your current password.",
    )
    expect(screen.getByLabelText("Six-digit recovery code")).toHaveProperty("value", "123456")
    expect(mocks.navigate).not.toHaveBeenCalled()

    fireEvent.change(screen.getByLabelText("New password"), {
      target: { value: "RecoveredPassword123!" },
    })
    fireEvent.change(screen.getByLabelText("Confirm new password"), {
      target: { value: "RecoveredPassword123!" },
    })
    fireEvent.click(screen.getByRole("button", { name: "Verify code and continue" }))

    await waitFor(() => expect(mocks.navigate).toHaveBeenCalledWith("welcome"))
    expect(mocks.completeEmailVerificationRecovery).toHaveBeenCalledTimes(2)
  })

  it("requires the full cooldown before enabling resend, then starts a new cooldown", async () => {
    vi.useFakeTimers()
    mocks.requestPasswordReset.mockResolvedValue(undefined)
    render(<ForgotPasswordScreen initialEmail="person@example.com" />)
    fireEvent.click(screen.getByRole("button", { name: "Send reset instructions" }))
    await act(async () => {
      await Promise.resolve()
    })

    expect(screen.getByRole("timer").textContent).toContain("1:00")
    expect(screen.queryByRole("button", { name: "Resend email" })).toBeNull()
    await act(async () => {
      await vi.advanceTimersByTimeAsync(59_000)
    })
    expect(screen.getByRole("timer").textContent).toContain("0:01")
    await act(async () => {
      await vi.advanceTimersByTimeAsync(1_000)
    })
    expect(screen.getByRole("button", { name: "Resend email" })).toBeTruthy()

    fireEvent.click(screen.getByRole("button", { name: "Resend email" }))
    await act(async () => {
      await Promise.resolve()
    })
    expect(mocks.requestPasswordReset).toHaveBeenCalledTimes(2)
    expect(screen.getByRole("timer").textContent).toContain("1:00")
  })

  it("returns to the form and clears the prior email when choosing another address", async () => {
    mocks.requestPasswordReset.mockResolvedValueOnce(undefined)
    render(<ForgotPasswordScreen initialEmail="person@example.com" />)
    fireEvent.click(screen.getByRole("button", { name: "Send reset instructions" }))
    await screen.findByRole("heading", { name: "Check your email" })
    fireEvent.click(screen.getByRole("button", { name: "Use a different email" }))

    expect(screen.getByRole("heading", { name: "Reset your password" })).toBeTruthy()
    expect(screen.getByLabelText("Email")).toHaveProperty("value", "")
  })

  it("prevents duplicate submissions while the request is in flight", async () => {
    let resolveRequest!: () => void
    mocks.requestPasswordReset.mockImplementationOnce(
      () =>
        new Promise<void>((resolve) => {
          resolveRequest = resolve
        }),
    )
    render(<ForgotPasswordScreen initialEmail="person@example.com" />)
    const submit = screen.getByRole("button", { name: "Send reset instructions" })
    fireEvent.click(submit)
    fireEvent.click(submit)

    expect(mocks.requestPasswordReset).toHaveBeenCalledTimes(1)
    expect((screen.getByRole("button", { name: "Sending…" }) as HTMLButtonElement).disabled).toBe(
      true,
    )
    await act(async () => resolveRequest())
    expect(await screen.findByRole("heading", { name: "Check your email" })).toBeTruthy()
  })

  it("keeps the form editable after a network failure and allows an explicit retry", async () => {
    mocks.requestPasswordReset
      .mockRejectedValueOnce(new TypeError("offline"))
      .mockResolvedValueOnce(undefined)
    render(<ForgotPasswordScreen initialEmail="person@example.com" />)
    fireEvent.click(screen.getByRole("button", { name: "Send reset instructions" }))
    expect((await screen.findByRole("alert")).textContent).toContain("Unable to request")
    expect(screen.getByLabelText("Email")).toHaveProperty("value", "person@example.com")

    fireEvent.click(screen.getByRole("button", { name: "Send reset instructions" }))
    expect(await screen.findByRole("heading", { name: "Check your email" })).toBeTruthy()
    expect(mocks.requestPasswordReset).toHaveBeenCalledTimes(2)
  })

  it("keeps the confirmation and cooldown after a resend failure so it can be retried later", async () => {
    vi.useFakeTimers()
    mocks.requestPasswordReset
      .mockResolvedValueOnce(undefined)
      .mockRejectedValueOnce(new TypeError("offline"))
      .mockResolvedValueOnce(undefined)
    render(<ForgotPasswordScreen initialEmail="person@example.com" />)
    fireEvent.click(screen.getByRole("button", { name: "Send reset instructions" }))
    await act(async () => {
      await Promise.resolve()
    })
    await act(async () => {
      await vi.advanceTimersByTimeAsync(60_000)
    })

    fireEvent.click(screen.getByRole("button", { name: "Resend email" }))
    await act(async () => {
      await Promise.resolve()
    })
    expect(screen.getByRole("heading", { name: "Check your email" })).toBeTruthy()
    expect(screen.getByRole("alert").textContent).toContain("Unable to request")
    expect(screen.getByRole("timer").textContent).toContain("1:00")

    await act(async () => {
      await vi.advanceTimersByTimeAsync(60_000)
    })
    fireEvent.click(screen.getByRole("button", { name: "Resend email" }))
    await act(async () => {
      await Promise.resolve()
    })
    expect(mocks.requestPasswordReset).toHaveBeenCalledTimes(3)
    expect(screen.queryByRole("alert")).toBeNull()
  })

  it("requests from a real form, and moves focus to the error when it fails", async () => {
    mocks.requestPasswordReset.mockRejectedValueOnce(
      new ApiError("Unable to connect to DirtyDuty. Please try again.", null, "network"),
    )
    render(<ForgotPasswordScreen initialEmail="person@example.com" />)
    const submit = screen.getByRole("button", { name: "Send reset instructions" })
    expect(submit.getAttribute("type")).toBe("submit")
    fireEvent.submit(submit.closest("form")!)
    fireEvent.submit(submit.closest("form")!)
    expect(mocks.requestPasswordReset).toHaveBeenCalledOnce()

    const alert = await screen.findByRole("alert")
    await waitFor(() => expect(document.activeElement).toBe(alert))
  })

  it("starts from an email Register handed over, without web storage", () => {
    handOffEmail("sam@example.com")
    render(<ForgotPasswordScreen />)
    expect((screen.getByLabelText("Email") as HTMLInputElement).value).toBe("sam@example.com")
    expect(JSON.stringify(window.sessionStorage)).not.toContain("sam@example.com")
  })
})
