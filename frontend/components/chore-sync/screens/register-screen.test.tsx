// @vitest-environment jsdom

import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { ApiError } from "@/lib/auth/api"

const mocks = vi.hoisted(() => ({
  navigate: vi.fn(),
  redirect: vi.fn(),
  register: vi.fn(),
  googleEnabled: false,
  joinLink: null as null | {
    pending: { token: string; autoJoin: boolean } | null
    householdName: string | null
  },
}))

vi.mock("@/lib/auth/auth-context", () => ({
  useAuth: () => ({
    register: mocks.register,
    features: { google: mocks.googleEnabled, passwordReset: true, emailVerification: true },
  }),
}))

vi.mock("@/lib/chore-sync/store", () => ({
  useChoreSync: () => ({ navigate: mocks.navigate, redirect: mocks.redirect }),
}))

vi.mock("@/lib/household/join-link-context", () => ({
  useOptionalJoinLink: () => mocks.joinLink,
}))

import { forgetAgeRefusal, rememberAgeRefusal } from "@/lib/auth/age-refusal"
import { rememberLastSignIn } from "@/lib/auth/last-sign-in"
import { clearAllAuthDrafts, readHandedOffEmail } from "@/lib/auth/auth-draft"
import { RegisterScreen } from "./register-screen"
import styles from "./auth-screens.module.css"

/** Generated per run: no credential-like literals in the source. */
function generatedSecret() {
  return `pw-${crypto.randomUUID()}`
}

function fill({
  name = "Existing User",
  email = "person@example.com",
  password = generatedSecret(),
  confirm = password,
  terms = true,
  born = { month: "6", year: "1990" },
}: Partial<Record<"name" | "email" | "password" | "confirm", string>> & {
  terms?: boolean
  born?: { month: string; year: string }
} = {}) {
  fireEvent.change(screen.getByLabelText("What should housemates call you?"), {
    target: { value: name },
  })
  fireEvent.change(screen.getByLabelText("Email"), { target: { value: email } })
  fireEvent.change(screen.getByLabelText("Password"), { target: { value: password } })
  fireEvent.change(screen.getByLabelText("Confirm password"), { target: { value: confirm } })
  fireEvent.change(screen.getByLabelText("Month"), { target: { value: born.month } })
  fireEvent.change(screen.getByLabelText("Year"), { target: { value: born.year } })
  if (terms) fireEvent.click(screen.getByRole("checkbox"))
  return password
}

describe("RegisterScreen", () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.googleEnabled = false
    mocks.joinLink = null
    window.sessionStorage.clear()
    window.localStorage.clear()
    clearAllAuthDrafts()
    forgetAgeRefusal()
  })

  afterEach(() => cleanup())

  it("shows the shared accessible Google action only when enabled", () => {
    mocks.googleEnabled = true
    render(<RegisterScreen />)

    const button = screen.getByRole("button", { name: "Continue with Google" })
    expect(button.querySelector(".google-sign-in-icon")?.textContent).toBe("G")
    expect(button.querySelector(".google-sign-in-label")?.textContent).toBe("Continue with Google")
    expect(button.className).toContain(styles.googleButton)
  })

  it.each(["email", "google"] as const)("never shows a last-used badge (%s)", (method) => {
    mocks.googleEnabled = true
    rememberLastSignIn(method)
    render(<RegisterScreen />)

    expect(screen.queryByText(/Last used/)).toBeNull()
    expect(screen.getByRole("button", { name: "Continue with Google" })).toBeTruthy()
  })

  it("offers sign-in and recovery while preserving the entered email", async () => {
    mocks.register.mockRejectedValueOnce(
      new ApiError(
        "Unable to complete registration with this email. If you've registered before, try signing in or recovering your account.",
        409,
        "conflict",
      ),
    )
    render(<RegisterScreen />)
    fill()
    fireEvent.click(screen.getByRole("button", { name: "Create account" }))

    await screen.findByRole("alert")
    fireEvent.click(screen.getByRole("button", { name: "Forgot password" }))

    expect(readHandedOffEmail()).toBe("person@example.com")
    expect(JSON.stringify(window.sessionStorage)).not.toContain("person@example.com")
    expect(mocks.navigate).toHaveBeenCalledWith("forgot-password")
  })

  it("uses the same centered stacked brand while retaining back navigation", () => {
    render(<RegisterScreen />)
    const brand = screen.getByRole("banner")
    expect(brand.hasAttribute("data-brand-header")).toBe(true)
    expect(brand.querySelector('img[alt="DirtyDuty"]')).toBeTruthy()
    expect(brand.textContent).toContain("Keep your home running smoothly")
    expect(within(brand).getByRole("button", { name: "Back to sign in" })).toBeTruthy()
    expect(screen.getByRole("heading", { name: "Create account" }).className).toContain(
      styles.title,
    )
  })

  it("is a real form: Enter submits once, and only the primary button submits", async () => {
    let finish!: (user: { emailVerified: boolean }) => void
    mocks.register.mockReturnValueOnce(new Promise((resolve) => (finish = resolve)))
    render(<RegisterScreen />)
    const password = fill({ name: "  Sam  " })

    const submit = screen.getByRole("button", { name: "Create account" })
    expect(submit.getAttribute("type")).toBe("submit")
    const form = submit.closest("form")!
    expect(form.noValidate).toBe(true)
    for (const button of screen.getAllByRole("button")) {
      if (button !== submit) expect(button.getAttribute("type")).toBe("button")
    }

    fireEvent.submit(form)
    fireEvent.submit(form)
    expect(mocks.register).toHaveBeenCalledOnce()
    expect(mocks.register).toHaveBeenCalledWith({
      displayName: "Sam",
      email: "person@example.com",
      password,
      termsAccepted: true,
      privacyPolicyAcknowledged: true,
      bornIn: { month: 6, year: 1990 },
    })
    expect(
      (screen.getByRole("button", { name: "Creating account…" }) as HTMLButtonElement).disabled,
    ).toBe(true)

    finish({ emailVerified: false })
    await waitFor(() => expect(mocks.redirect).toHaveBeenCalledWith("verify-email"))
  })

  it("asks once what housemates should call you, with a permanent password hint", () => {
    render(<RegisterScreen />)
    const name = screen.getByLabelText("What should housemates call you?")
    expect(name.getAttribute("autocomplete")).toBe("name")
    expect(screen.getByText("You can change it later in Profile.")).toBeTruthy()
    const password = screen.getByLabelText("Password")
    const hint = screen.getByText("At least 12 characters")
    expect(password.getAttribute("aria-describedby")).toContain(hint.id)
  })

  it("checks every field before sending and moves focus to the first problem", async () => {
    render(<RegisterScreen />)
    fill({ name: "A", email: "not-an-email", password: "short", terms: false })
    fireEvent.click(screen.getByRole("button", { name: "Create account" }))

    expect(mocks.register).not.toHaveBeenCalled()
    const name = screen.getByLabelText("What should housemates call you?")
    expect(name.getAttribute("aria-invalid")).toBe("true")
    expect(screen.getByLabelText("Email").getAttribute("aria-invalid")).toBe("true")
    expect(screen.getByLabelText("Password").getAttribute("aria-invalid")).toBe("true")
    expect(screen.getByText("Enter a name between 2 and 100 characters.")).toBeTruthy()
    expect(screen.getByText("Enter a valid email address.")).toBeTruthy()
    expect(screen.getByText("Use between 12 and 128 characters.")).toBeTruthy()
    expect(screen.getByRole("alert").textContent).toContain("Terms of Service")
    await waitFor(() => expect(document.activeElement).toBe(name))
  })

  it("catches mismatched passwords and a missing tick on the client", async () => {
    render(<RegisterScreen />)
    fill({ confirm: generatedSecret() })
    fireEvent.click(screen.getByRole("button", { name: "Create account" }))
    expect(mocks.register).not.toHaveBeenCalled()
    const confirm = screen.getByLabelText("Confirm password")
    expect(confirm.getAttribute("aria-invalid")).toBe("true")
    expect(screen.getByText("Passwords do not match.")).toBeTruthy()
    await waitFor(() => expect(document.activeElement).toBe(confirm))
  })

  it("shows the server's field messages on the matching fields", async () => {
    mocks.register.mockRejectedValueOnce(
      new ApiError("Please check your information and try again.", 400, "validation", {
        message:
          "{displayName=Display name must be between 2 and 100 characters, password=Password must be between 12 and 128 characters}",
      }),
    )
    render(<RegisterScreen />)
    fill()
    fireEvent.click(screen.getByRole("button", { name: "Create account" }))

    const name = screen.getByLabelText("What should housemates call you?")
    await waitFor(() => expect(name.getAttribute("aria-invalid")).toBe("true"))
    expect(screen.getByText("Display name must be between 2 and 100 characters.")).toBeTruthy()
    expect(screen.getByText("Password must be between 12 and 128 characters.")).toBeTruthy()
    expect(screen.queryByText("Please check your information and try again.")).toBeNull()
    await waitFor(() => expect(document.activeElement).toBe(name))
  })

  it("moves focus to a general error after a failed submit", async () => {
    mocks.register.mockRejectedValueOnce(
      new ApiError("Unable to connect to DirtyDuty. Please try again.", null, "network"),
    )
    render(<RegisterScreen />)
    fill()
    fireEvent.click(screen.getByRole("button", { name: "Create account" }))

    const alert = await screen.findByRole("alert")
    expect(alert.textContent).toContain("Unable to connect")
    await waitFor(() => expect(document.activeElement).toBe(alert))
  })

  it("keeps the name and email when the screen comes back, with nothing in web storage", () => {
    const view = render(<RegisterScreen />)
    const password = fill({ name: "Sam", email: "sam@example.com" })
    for (const storage of [window.sessionStorage, window.localStorage]) {
      const stored = JSON.stringify(storage)
      expect(stored).not.toContain("sam@example.com")
      expect(stored).not.toContain("Sam")
      expect(stored).not.toContain(password)
    }
    view.unmount()

    render(<RegisterScreen />)
    expect(
      (screen.getByLabelText("What should housemates call you?") as HTMLInputElement).value,
    ).toBe("Sam")
    expect((screen.getByLabelText("Email") as HTMLInputElement).value).toBe("sam@example.com")
    expect((screen.getByLabelText("Password") as HTMLInputElement).value).toBe("")
  })

  it("names the household and returns to the invite when a join link is pending", () => {
    mocks.joinLink = { pending: { token: "t", autoJoin: true }, householdName: "Maple House" }
    render(<RegisterScreen />)
    expect(screen.getByText("Create an account to join Maple House.")).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Back to invite" }))
    expect(mocks.navigate).toHaveBeenCalledWith("join-link")
    expect(screen.queryByRole("button", { name: "Back to sign in" })).toBeNull()
  })

  it("leaves unusual but valid addresses to the server, like a quoted local part", async () => {
    mocks.register.mockReturnValueOnce(new Promise(() => {}))
    render(<RegisterScreen />)
    fill({ email: '"sam smith"@example.com' })
    fireEvent.click(screen.getByRole("button", { name: "Create account" }))
    expect(mocks.register).toHaveBeenCalledWith(
      expect.objectContaining({ email: '"sam smith"@example.com' }),
    )
    expect(screen.queryByText("Enter a valid email address.")).toBeNull()
  })

  it("still catches an address with nothing on one side of the @", () => {
    render(<RegisterScreen />)
    fill({ email: "sam@" })
    fireEvent.click(screen.getByRole("button", { name: "Create account" }))
    expect(mocks.register).not.toHaveBeenCalled()
    expect(screen.getByText("Enter a valid email address.")).toBeTruthy()
  })

  it("asks when you were born above the terms, without saying why", () => {
    render(<RegisterScreen />)
    const question = screen.getByRole("group", { name: "When were you born?" })
    const month = within(question).getByLabelText("Month") as HTMLSelectElement
    expect(month.options).toHaveLength(13)
    expect((within(question).getByLabelText("Year") as HTMLSelectElement).value).toBe("")
    expect(
      question.compareDocumentPosition(screen.getByRole("checkbox")) &
        Node.DOCUMENT_POSITION_FOLLOWING,
    ).toBeTruthy()
    expect(document.body.textContent).not.toMatch(/\b13\b/)
  })

  it.each([
    ["nothing chosen", { month: "", year: "" }],
    ["no month", { month: "", year: "1990" }],
    ["a month still to come", { month: "12", year: "2026" }],
  ])("asks again for the month and year: %s", async (_name, born) => {
    vi.useFakeTimers({ now: new Date("2026-11-15T12:00:00Z"), toFake: ["Date"] })
    try {
      render(<RegisterScreen />)
      fill({ born })
      fireEvent.click(screen.getByRole("button", { name: "Create account" }))
      expect(mocks.register).not.toHaveBeenCalled()
      const month = screen.getByLabelText("Month")
      const error = screen.getByText("Choose the month and year you were born.")
      expect(month.getAttribute("aria-invalid")).toBe("true")
      expect(month.getAttribute("aria-describedby")).toBe(error.id)
      await waitFor(() => expect(document.activeElement).toBe(month))
    } finally {
      vi.useRealTimers()
    }
  })

  it("shows the server's own objection to the month and year on the question", async () => {
    mocks.register.mockRejectedValueOnce(
      new ApiError("Choose the month and year you were born.", 400, "validation", {
        error: "BIRTH_MONTH_INVALID",
      }),
    )
    render(<RegisterScreen />)
    fill()
    fireEvent.click(screen.getByRole("button", { name: "Create account" }))
    await waitFor(() =>
      expect(screen.getByLabelText("Year").getAttribute("aria-invalid")).toBe("true"),
    )
  })

  it("replaces the form after an answer under 13", async () => {
    mocks.register.mockRejectedValueOnce(
      new ApiError("Refused", 403, "forbidden", { error: "AGE_REQUIREMENT" }),
    )
    render(<RegisterScreen />)
    fill({ email: "kid@example.com" })
    fireEvent.click(screen.getByRole("button", { name: "Create account" }))

    expect(
      await screen.findByText(
        "You can't create a DirtyDuty account right now. DirtyDuty is for people aged 13 and over.",
      ),
    ).toBeTruthy()
    expect(screen.queryByLabelText("Email")).toBeNull()
    expect(screen.queryByRole("button", { name: "Create account" })).toBeNull()
  })

  it("offers no form again in a browser session where sign-up was refused", () => {
    rememberAgeRefusal()
    // Only that it happened, never the answer.
    expect({ ...window.sessionStorage }).toEqual({ "dirtyduty.sign-up-refused": "1" })
    render(<RegisterScreen />)
    expect(screen.queryByLabelText("Email")).toBeNull()
    fireEvent.click(screen.getAllByRole("button", { name: "Back to sign in" })[0])
    expect(mocks.navigate).toHaveBeenCalledWith("login")
  })

  it("marks every field and the consent box as required, with our own validation in charge", () => {
    render(<RegisterScreen />)
    for (const label of [
      "What should housemates call you?",
      "Email",
      "Password",
      "Confirm password",
    ]) {
      const input = screen.getByLabelText(label) as HTMLInputElement
      expect(input.required).toBe(true)
      expect(input.getAttribute("aria-required")).toBe("true")
    }
    const consent = screen.getByRole("checkbox") as HTMLInputElement
    expect(consent.required).toBe(true)
    expect(consent.getAttribute("aria-required")).toBe("true")
    expect(consent.closest("form")!.noValidate).toBe(true)
  })
})
