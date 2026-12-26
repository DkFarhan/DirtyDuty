// @vitest-environment jsdom

import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react"
import { ApiError } from "@/lib/auth/api"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"

const mocks = vi.hoisted(() => ({
  navigate: vi.fn(),
  auth: {
    login: vi.fn(),
    authNotice: null,
    dismissAuthNotice: vi.fn(),
    features: { google: false, passwordReset: false, emailVerification: true },
    completeGoogleLink: vi.fn(),
  },
}))

vi.mock("@/lib/auth/auth-context", () => ({
  useAuth: () => mocks.auth,
}))

vi.mock("@/lib/chore-sync/store", () => ({
  // redirect (replacing the history entry) shares the spy: the tests check where it goes.
  useChoreSync: () => ({ navigate: mocks.navigate, redirect: mocks.navigate }),
}))

import { clearAllAuthDrafts } from "@/lib/auth/auth-draft"
import { rememberLastSignIn } from "@/lib/auth/last-sign-in"
import { LoginScreen } from "./login-screen"
import styles from "./auth-screens.module.css"

describe("LoginScreen", () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.auth.features.google = false
    window.sessionStorage.clear()
    window.localStorage.clear()
    clearAllAuthDrafts()
  })

  afterEach(() => cleanup())

  it("does not expose a separate pending signup recovery flow", () => {
    render(<LoginScreen />)
    expect(screen.queryByRole("button", { name: "Recover a pending signup" })).toBeNull()
    expect(screen.queryByRole("button", { name: "Continue with Google" })).toBeNull()
    expect(screen.getByRole("button", { name: "Sign in" })).toBeTruthy()
    expect(screen.getByRole("button", { name: "Sign up" })).toBeTruthy()
  })

  it("shows a centered Google action with a separate green mark when enabled", () => {
    mocks.auth.features.google = true
    render(<LoginScreen />)

    const button = screen.getByRole("button", { name: "Continue with Google" })
    const icon = button.querySelector(".google-sign-in-icon")
    expect(icon?.textContent).toBe("G")
    expect(icon?.getAttribute("aria-hidden")).toBe("true")
    expect(button.querySelector(".google-sign-in-label")?.textContent).toBe("Continue with Google")
    expect(button.className).toContain(styles.googleButton)
  })

  it("marks email as last used, described by its badge", () => {
    mocks.auth.features.google = true
    rememberLastSignIn("email")
    render(<LoginScreen />)

    const badge = screen.getByText("Last used")
    expect(screen.getByLabelText("Email").getAttribute("aria-describedby")).toBe(badge.id)
    expect(badge.closest("[role=status], [aria-live]")).toBeNull()
    expect(screen.getByRole("button", { name: "Continue with Google" })).toBeTruthy()
  })

  it("marks Google as last used, in the button's name but not its label", () => {
    mocks.auth.features.google = true
    rememberLastSignIn("google")
    render(<LoginScreen />)

    const button = screen.getByRole("button", { name: /^Continue with Google ?, ?Last used$/ })
    // From its content: an aria-label would not match what the button shows (axe).
    expect(button.hasAttribute("aria-label")).toBe(false)
    expect(button.querySelector(".google-sign-in-label")?.textContent).toBe("Continue with Google")
    expect(screen.getByLabelText("Email").hasAttribute("aria-describedby")).toBe(false)
  })

  it("shows no badge when nothing is remembered, or without Google sign-in", () => {
    mocks.auth.features.google = true
    const view = render(<LoginScreen />)
    expect(screen.queryByText(/Last used/)).toBeNull()
    view.unmount()

    mocks.auth.features.google = false
    rememberLastSignIn("email")
    render(<LoginScreen />)
    expect(screen.queryByText(/Last used/)).toBeNull()
    expect(screen.getByLabelText("Email").hasAttribute("aria-describedby")).toBe(false)
  })

  it("uses the centered stacked brand above the left-aligned introduction", () => {
    render(<LoginScreen />)
    const brand = screen.getByRole("banner")
    expect(brand.hasAttribute("data-brand-header")).toBe(true)
    expect(brand.querySelector('img[alt="DirtyDuty"]')).toBeTruthy()
    expect(brand.textContent).toContain("Keep your home running smoothly")
    expect(screen.getByRole("heading", { name: "Welcome back" }).className).toContain(styles.title)
    expect(
      screen.getByText("Sign in to pick up where your household left off.").className,
    ).toContain(styles.description)
  })

  it("signs in from a real form: Enter submits once, and the other buttons don't submit", async () => {
    // Generated per run: no credential-like literals in the source.
    const secret = `pw-${crypto.randomUUID()}`
    let finish!: (user: { emailVerified: boolean }) => void
    mocks.auth.login.mockReturnValueOnce(new Promise((resolve) => (finish = resolve)))
    render(<LoginScreen />)
    fireEvent.change(screen.getByLabelText("Email"), { target: { value: "sam@example.com" } })
    fireEvent.change(screen.getByLabelText("Password"), { target: { value: secret } })

    const submit = screen.getByRole("button", { name: "Sign in" })
    expect(submit.getAttribute("type")).toBe("submit")
    const form = submit.closest("form")!
    expect(form.noValidate).toBe(true)
    for (const button of screen.getAllByRole("button")) {
      if (button !== submit) expect(button.getAttribute("type")).toBe("button")
    }
    fireEvent.submit(form)
    fireEvent.submit(form)
    expect(mocks.auth.login).toHaveBeenCalledOnce()
    expect(mocks.auth.login).toHaveBeenCalledWith("sam@example.com", secret)

    finish({ emailVerified: true })
    await waitFor(() => expect(mocks.navigate).toHaveBeenCalledWith("welcome"))
  })

  it("moves focus to the error after a failed sign-in, and keeps the email when the screen comes back, never in web storage", async () => {
    mocks.auth.login.mockRejectedValueOnce(
      new ApiError("Invalid email or password", 401, "unauthenticated"),
    )
    const view = render(<LoginScreen />)
    fireEvent.change(screen.getByLabelText("Email"), { target: { value: "sam@example.com" } })
    fireEvent.change(screen.getByLabelText("Password"), {
      target: { value: `pw-${crypto.randomUUID()}` },
    })
    fireEvent.click(screen.getByRole("button", { name: "Sign in" }))

    const alert = await screen.findByRole("alert")
    expect(alert.textContent).toBe("Invalid email or password")
    await waitFor(() => expect(document.activeElement).toBe(alert))

    expect(JSON.stringify(window.sessionStorage)).not.toContain("sam@example.com")
    expect(JSON.stringify(window.localStorage)).not.toContain("sam@example.com")
    view.unmount()
    render(<LoginScreen />)
    expect((screen.getByLabelText("Email") as HTMLInputElement).value).toBe("sam@example.com")
    expect((screen.getByLabelText("Password") as HTMLInputElement).value).toBe("")
  })
})
