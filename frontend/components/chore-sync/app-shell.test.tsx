// @vitest-environment jsdom

import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import "@/test/every-screen"
import { AppShell } from "./app-shell"
import statusStyles from "./app-shell-status.module.css"
import authStyles from "./screens/auth-screens.module.css"
import { clearCsrfToken } from "../../lib/auth/api"
import { stubAuthFeatures } from "../../test/stub-auth-features"

// Usage beacons are fire-and-forget and covered in lib/analytics; keep them out of the request
// counts these tests assert.
vi.mock("@/lib/analytics", () => ({
  linkUser: vi.fn(),
  trackAuthStart: vi.fn(),
  trackVisit: vi.fn(),
}))

vi.mock("@/lib/notifications/api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@/lib/notifications/api")>()
  return {
    ...actual,
    notificationApi: {
      ...actual.notificationApi,
      preferences: () =>
        Promise.resolve({
          choreAssignedEnabled: true,
          choreRemindersEnabled: true,
          overdueEnabled: true,
          choreCompletionEnabled: true,
          householdUpdatesEnabled: true,
          quietHoursStart: null,
          quietHoursEnd: null,
          notificationStyleOverride: null,
          householdNotificationStyle: "NORMAL",
          funnyNotificationsEnabled: false,
          competitiveNotificationsEnabled: true,
          pushEnabled: false,
        }),
    },
  }
})

const fetchMock = vi.fn<typeof fetch>()

// Generated per run: no password- or token-like literals in the source.
const SECRET = `pw-${crypto.randomUUID()}`
const OTHER_SECRET = `pw-${crypto.randomUUID()}`
const NEW_SECRET = `pw-${crypto.randomUUID()}`
const CURRENT_SECRET = `pw-${crypto.randomUUID()}`
function generatedResetToken() {
  const bytes = crypto.getRandomValues(new Uint8Array(32))
  return btoa(String.fromCharCode(...bytes))
    .replace(/\+/g, "-")
    .replace(/\//g, "_")
    .replace(/=+$/, "")
}

/**
 * The reset page's server: signed out, a CSRF token, the link check (valid unless said
 * otherwise) and the reset itself.
 */
function resetServer({
  valid = true,
  confirm = jsonResponse({ message: "Password changed successfully." }),
}: { valid?: boolean; confirm?: Response } = {}) {
  fetchMock.mockImplementation(async (input) => {
    const url = String(input)
    if (url.endsWith("/api/auth/me")) return jsonResponse({}, 401)
    if (url.endsWith("/api/auth/csrf")) {
      return jsonResponse({ token: "reset-csrf", headerName: "X-CSRF-TOKEN" })
    }
    if (url.endsWith("/api/auth/password-reset/check")) return jsonResponse({ valid })
    if (url.endsWith("/api/auth/password-reset/confirm")) return confirm
    return jsonResponse({}, 404)
  })
}

function requestsTo(path: string) {
  return fetchMock.mock.calls.filter(([url]) => String(url).endsWith(path))
}
const user = {
  userId: "user-1",
  displayName: "Browser User",
  email: "user@example.com",
  emailVerified: true,
  hasPassword: true,
  authProviders: ["PASSWORD"],
  legalAcceptanceRequired: false,
  displayNamePersonalizationPending: false,
}

function jsonResponse(payload: unknown, status = 200) {
  return new Response(JSON.stringify(payload), {
    status,
    headers: { "content-type": "application/json" },
  })
}

async function openLogin() {
  render(<AppShell />)
  await screen.findByRole("button", { name: "Sign in" }, { timeout: 3_000 })
  expect(screen.getByRole("img", { name: "DirtyDuty" })).toBeTruthy()
  expect(screen.getByRole("button", { name: "Sign in" }).className).toContain("auth-primary-button")
  expect(document.querySelector(".auth-logo-surface")).toBeTruthy()
  expect(document.querySelector(".max-w-none")).toBeTruthy()
  expect(document.querySelector(".max-w-sm")).toBeNull()
}

async function fillAndSubmitRegistration() {
  fireEvent.click(screen.getByRole("button", { name: "Sign up" }))
  fireEvent.change(screen.getByLabelText("What should housemates call you?"), {
    target: { value: user.displayName },
  })
  fireEvent.change(screen.getByLabelText("Email"), { target: { value: user.email } })
  fireEvent.change(screen.getByLabelText("Password"), { target: { value: SECRET } })
  fireEvent.change(screen.getByLabelText("Confirm password"), {
    target: { value: SECRET },
  })
  fireEvent.change(screen.getByLabelText("Month"), { target: { value: "1" } })
  fireEvent.change(screen.getByLabelText("Year"), { target: { value: "1990" } })
  fireEvent.click(screen.getByRole("checkbox", { name: /I agree to the Terms of Service/ }))
  fireEvent.click(screen.getByRole("button", { name: "Create account" }))
}

describe("authentication screens", () => {
  beforeEach(() => {
    fetchMock.mockReset()
    stubAuthFeatures(fetchMock)
    clearCsrfToken()
  })

  afterEach(() => {
    cleanup()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
    clearCsrfToken()
    window.history.replaceState({}, "", "/")
  })

  it("restores the legal-acceptance return screen after auth restoration and consumes its URL", async () => {
    fetchMock.mockImplementation(async (input) => {
      if (String(input).endsWith("/api/auth/me"))
        return jsonResponse({ ...user, legalAcceptanceRequired: true })
      if (String(input).endsWith("/api/households"))
        return jsonResponse({ message: "Legal acceptance required" }, 403)
      return jsonResponse({}, 404)
    })
    window.history.replaceState({}, "", "/?screen=legal-acceptance")

    render(<AppShell />)

    expect(
      await screen.findByRole("heading", { name: "Review our policies" }, { timeout: 3_000 }),
    ).toBeTruthy()
    expect(screen.getByRole("link", { name: /Terms of Service/ }).getAttribute("href")).toBe(
      "/terms?returnTo=legal-acceptance",
    )
    expect(screen.getByRole("link", { name: /Privacy Policy/ }).getAttribute("href")).toBe(
      "/privacy?returnTo=legal-acceptance",
    )
    expect(screen.queryByText("Unable to load your households. Please try again.")).toBeNull()
    expect(window.location.search).toBe("")
  })

  it("returns someone who passes the review to the invite link they had opened", async () => {
    let reviewDue = true
    const token = "invite-token-".padEnd(43, "a")
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input)
      if (url.endsWith("/api/auth/me"))
        return jsonResponse({
          ...user,
          legalAcceptanceRequired: reviewDue,
          ageConfirmationRequired: reviewDue,
        })
      if (url.endsWith("/api/auth/csrf"))
        return jsonResponse({ token: "csrf", headerName: "X-CSRF-TOKEN" })
      if (url.endsWith("/api/auth/legal-acceptance") && init?.method === "POST") {
        reviewDue = false
        return new Response(null, { status: 204 })
      }
      if (url.endsWith("/api/households")) return jsonResponse([])
      return jsonResponse({}, 404)
    })

    render(<AppShell initialScreen="join-link" joinToken={token} />)
    await screen.findByRole("heading", { name: "Review our policies" }, { timeout: 3_000 })
    expect(fetchMock.mock.calls.some(([url]) => String(url).endsWith("/api/households"))).toBe(
      false,
    )
    fireEvent.change(screen.getByLabelText("Month"), { target: { value: "1" } })
    fireEvent.change(screen.getByLabelText("Year"), { target: { value: "1990" } })
    fireEvent.click(screen.getByRole("checkbox"))
    fireEvent.click(screen.getByRole("button", { name: "Continue" }))

    // The invite screen looks the link up; Welcome would never ask for it.
    await waitFor(() =>
      expect(
        fetchMock.mock.calls.some(
          ([url, init]) =>
            String(url).includes("invite") || String(init?.body ?? "").includes(token),
        ),
      ).toBe(true),
    )
    expect(screen.queryByRole("heading", { name: "Review our policies" })).toBeNull()
  })

  it("restores Privacy & security only after auth is ready and removes the consumed screen parameter", async () => {
    let resolveMe!: (response: Response) => void
    fetchMock.mockReturnValueOnce(new Promise((resolve) => (resolveMe = resolve)))
    fetchMock.mockResolvedValueOnce(
      jsonResponse([
        {
          id: "home-1",
          name: "Apartment 305",
          timezone: "America/Sao_Paulo",
          currentUserRole: "OWNER",
          createdAt: "2026-09-25T12:00:00Z",
        },
      ]),
    )
    window.history.replaceState({}, "", "/?screen=privacy-security")

    render(<AppShell />)
    expect(screen.getByRole("status", { name: "Starting DirtyDuty" })).toBeTruthy()
    expect(screen.getByText("Loading…").closest('[aria-hidden="true"]')).toBeTruthy()
    expect(screen.queryByRole("heading", { name: "Privacy & security" })).toBeNull()
    expect(screen.queryByRole("button", { name: "Sign in" })).toBeNull()

    resolveMe(jsonResponse(user))

    expect(
      await screen.findByRole("heading", { name: "Privacy & security" }, { timeout: 3_000 }),
    ).toBeTruthy()
    expect(screen.queryByText("Welcome!")).toBeNull()
    expect(window.location.search).toBe("")
  })

  it("opens a Board post from a notification's URL in place, so Back doesn't reopen it", async () => {
    fetchMock.mockImplementation(async (input) => {
      const url = String(input)
      if (url.endsWith("/api/auth/me")) return jsonResponse(user)
      if (url.endsWith("/api/households")) {
        return jsonResponse([
          {
            id: "home-1",
            name: "Apartment 305",
            timezone: "America/Sao_Paulo",
            currentUserRole: "OWNER",
            createdAt: "2026-09-25T12:00:00Z",
          },
        ])
      }
      return jsonResponse({}, 404)
    })
    window.history.replaceState({}, "", "/?screen=board&postId=post-1")
    const startLength = window.history.length

    render(<AppShell />)

    await waitFor(() => expect(window.history.state?.ddScreen).toBe("board-post"), {
      timeout: 3_000,
    })
    expect(window.history.state.ddView.boardPostId).toBe("post-1")
    expect(window.history.length).toBe(startLength)
    expect(window.location.search).toBe("")

    // Stamped for the signed-in user, so Back to it keeps the post.
    expect(window.history.state.ddViewUid).toBe(user.userId)
    const postEntry = window.history.state
    act(() => {
      window.dispatchEvent(new PopStateEvent("popstate", { state: postEntry }))
    })
    expect(window.history.state.ddScreen).toBe("board-post")
    expect(window.history.state.ddView.boardPostId).toBe("post-1")
  })

  it("shows optional name personalization for a new verified user after auth and household loading", async () => {
    fetchMock.mockImplementation(async (input) => {
      if (String(input).endsWith("/api/auth/me"))
        return jsonResponse({ ...user, displayNamePersonalizationPending: true })
      if (String(input).endsWith("/api/households")) return jsonResponse([])
      return jsonResponse({}, 404)
    })

    render(<AppShell />)

    expect(
      await screen.findByRole(
        "heading",
        {
          name: "What should your housemates call you?",
        },
        { timeout: 3_000 },
      ),
    ).toBeTruthy()
    expect((screen.getByRole("textbox", { name: "Display name" }) as HTMLInputElement).value).toBe(
      user.displayName,
    )
    expect(screen.queryByRole("button", { name: "Create a Household" })).toBeNull()
  })

  it("comes back to Create household after a reload for its missing file", async () => {
    window.sessionStorage.setItem(
      "dirtyduty-reload-visit",
      JSON.stringify({ screen: "create-household", view: {}, uid: user.userId }),
    )
    fetchMock.mockImplementation(async (input) => {
      if (String(input).endsWith("/api/auth/me")) return jsonResponse(user)
      if (String(input).endsWith("/api/households")) return jsonResponse([])
      return jsonResponse({}, 404)
    })

    render(<AppShell />)

    expect(
      await screen.findByRole("heading", { name: "Create household" }, { timeout: 3_000 }),
    ).toBeTruthy()
  })

  it("shows the splash and not Login until /me restores the session", async () => {
    let resolveMe!: (response: Response) => void
    fetchMock.mockReturnValueOnce(
      new Promise((resolve) => {
        resolveMe = resolve
      }),
    )
    fetchMock.mockResolvedValueOnce(jsonResponse([]))

    render(<AppShell />)
    expect(screen.getByRole("status", { name: "Starting DirtyDuty" })).toBeTruthy()
    expect(screen.getByText("Loading…").closest('[aria-hidden="true"]')).toBeTruthy()
    expect(screen.queryByRole("button", { name: "Sign in" })).toBeNull()
    expect(fetchMock).toHaveBeenCalledTimes(1)

    resolveMe(jsonResponse(user))
    expect(
      await screen.findByRole("heading", { name: "Welcome!" }, { timeout: 3_000 }),
    ).toBeTruthy()
    expect(screen.queryByRole("status", { name: "Starting DirtyDuty" })).toBeNull()
    expect(screen.getByRole("img", { name: "DirtyDuty" })).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Account & Privacy" }))
    expect(
      await screen.findByRole("heading", { name: "Privacy & security" }, { timeout: 3_000 }),
    ).toBeTruthy()
    expect(fetchMock).toHaveBeenCalledWith(
      "http://localhost:8080/api/auth/me",
      expect.objectContaining({
        credentials: "include",
      }),
    )
    expect(fetchMock.mock.calls[1][0]).toBe("http://localhost:8080/api/households")
  })

  it("does not replay the splash during internal navigation after startup", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}, 401))
    await openLogin()
    expect(screen.queryByRole("status", { name: "Starting DirtyDuty" })).toBeNull()

    fireEvent.click(screen.getByRole("button", { name: "Sign up" }))

    expect(screen.getByRole("heading", { name: "Create account" })).toBeTruthy()
    expect(screen.queryByRole("status", { name: "Starting DirtyDuty" })).toBeNull()
  })

  it("shows the sign-in screens in a saved dark theme", async () => {
    localStorage.setItem("dirtyduty-theme", "dark")
    fetchMock.mockResolvedValueOnce(jsonResponse({}, 401))

    await openLogin()

    await waitFor(() => {
      expect(document.documentElement.classList.contains("dark")).toBe(true)
      expect(document.documentElement.dataset.theme).toBe("dark")
    })

    fireEvent.click(screen.getByRole("button", { name: "Sign up" }))
    expect(screen.getByRole("heading", { name: "Create account" })).toBeTruthy()
    expect(document.documentElement.classList.contains("dark")).toBe(true)
    expect(localStorage.getItem("dirtyduty-theme")).toBe("dark")
  })

  it("shows the sign-in screens in a saved light theme", async () => {
    localStorage.setItem("dirtyduty-theme", "light")
    fetchMock.mockResolvedValueOnce(jsonResponse({}, 401))

    await openLogin()

    await waitFor(() => expect(document.documentElement.dataset.theme).toBe("light"))
    expect(document.documentElement.classList.contains("dark")).toBe(false)
  })

  it("toggles login password visibility without changing the value or submitting", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}, 401))
    await openLogin()

    const password = screen.getByLabelText("Password") as HTMLInputElement
    fireEvent.change(password, { target: { value: SECRET } })
    expect(password.type).toBe("password")

    const showButton = screen.getByRole("button", { name: "Show password" })
    expect(showButton.getAttribute("aria-pressed")).toBe("false")
    expect(showButton.getAttribute("type")).toBe("button")
    fireEvent.click(showButton)
    expect(password.type).toBe("text")
    expect(password.value).toBe(SECRET)
    expect(screen.getByRole("button", { name: "Hide password" }).getAttribute("aria-pressed")).toBe(
      "true",
    )

    fireEvent.click(screen.getByRole("button", { name: "Hide password" }))
    expect(password.type).toBe("password")
    expect(password.value).toBe(SECRET)
    expect(fetchMock).toHaveBeenCalledTimes(1)
  })

  it("keeps registration password toggles independent", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}, 401))
    await openLogin()
    fireEvent.click(screen.getByRole("button", { name: "Sign up" }))

    const password = screen.getByLabelText("Password") as HTMLInputElement
    const confirmation = screen.getByLabelText("Confirm password") as HTMLInputElement
    fireEvent.change(password, { target: { value: SECRET } })
    fireEvent.change(confirmation, { target: { value: SECRET } })

    fireEvent.click(screen.getAllByRole("button", { name: "Show password" })[0])
    expect(password.type).toBe("text")
    expect(password.value).toBe(SECRET)
    expect(confirmation.type).toBe("password")
    expect(confirmation.value).toBe(SECRET)
    expect(fetchMock).toHaveBeenCalledTimes(1)
  })

  it("requires Terms acceptance and keeps signup state with a safe new-tab link", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}, 401))
    await openLogin()
    fireEvent.click(screen.getByRole("button", { name: "Sign up" }))
    fireEvent.change(screen.getByLabelText("What should housemates call you?"), {
      target: { value: "Browser User" },
    })

    const termsLink = screen.getByRole("link", {
      name: "Terms of Service (opens in a new tab)",
    })
    expect(termsLink.getAttribute("href")).toBe("/terms?returnTo=register")
    expect(termsLink.getAttribute("target")).toBe("_blank")
    expect(termsLink.getAttribute("rel")).toContain("noopener")
    expect(termsLink.getAttribute("rel")).toContain("noreferrer")
    const privacyLink = screen.getByRole("link", {
      name: "Privacy Policy (opens in a new tab)",
    })
    expect(privacyLink.getAttribute("href")).toBe("/privacy?returnTo=register")
    expect(privacyLink.getAttribute("target")).toBe("_blank")
    expect(privacyLink.getAttribute("rel")).toContain("noopener")
    expect(privacyLink.getAttribute("rel")).toContain("noreferrer")

    fireEvent.click(screen.getByRole("button", { name: "Create account" }))

    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      "Please agree to the Terms of Service and acknowledge the Privacy Policy to create an account.",
    )
    expect(
      (screen.getByLabelText("What should housemates call you?") as HTMLInputElement).value,
    ).toBe("Browser User")
    expect(
      fetchMock.mock.calls.some(([url]) => url === "http://localhost:8080/api/auth/register"),
    ).toBe(false)
  })

  it("preserves password confirmation validation after Terms are accepted", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}, 401))
    await openLogin()
    fireEvent.click(screen.getByRole("button", { name: "Sign up" }))
    fireEvent.change(screen.getByLabelText("What should housemates call you?"), {
      target: { value: user.displayName },
    })
    fireEvent.change(screen.getByLabelText("Email"), { target: { value: user.email } })
    fireEvent.change(screen.getByLabelText("Password"), { target: { value: SECRET } })
    fireEvent.change(screen.getByLabelText("Confirm password"), {
      target: { value: OTHER_SECRET },
    })
    fireEvent.click(screen.getByRole("checkbox", { name: /I agree to the Terms of Service/ }))
    fireEvent.click(screen.getByRole("button", { name: "Create account" }))

    expect(await screen.findByText("Passwords do not match.")).toBeTruthy()
    expect(screen.getByLabelText("Confirm password").getAttribute("aria-invalid")).toBe("true")
    expect(
      fetchMock.mock.calls.some(([url]) => url === "http://localhost:8080/api/auth/register"),
    ).toBe(false)
  })

  it("registers, refreshes the authenticated user, and routes to verification", async () => {
    stubAuthFeatures(fetchMock, {
      google: false,
      passwordReset: false,
      emailVerification: true,
    })
    fetchMock
      .mockResolvedValueOnce(jsonResponse({ message: "Authentication required" }, 401))
      .mockResolvedValueOnce(
        jsonResponse({ token: "registration-csrf", headerName: "X-CSRF-TOKEN" }),
      )
      .mockResolvedValueOnce(jsonResponse({ userId: "user-1" }, 201))
      .mockResolvedValueOnce(jsonResponse({ token: "fresh-csrf", headerName: "X-CSRF-TOKEN" }))
      .mockResolvedValueOnce(
        jsonResponse({ ...user, emailVerified: false, displayNamePersonalizationPending: true }),
      )
      .mockResolvedValueOnce(
        jsonResponse({
          email: user.email,
          emailVerified: false,
          codeExpiresAt: null,
          resendAvailableAt: null,
          deliveryState: "SENT",
        }),
      )

    await openLogin()
    await fillAndSubmitRegistration()

    expect(
      await screen.findByRole("heading", { name: "Verify your email" }, { timeout: 3_000 }),
    ).toBeTruthy()
    expect(await screen.findByText("We sent you a verification code.")).toBeTruthy()
    expect(document.querySelector("main[class*='emailPage']")?.closest(".max-w-none")).toBeTruthy()
    expect(
      screen.queryByRole("heading", { name: "What should your housemates call you?" }),
    ).toBeNull()
    expect(fetchMock).toHaveBeenCalledTimes(6)
    expect(fetchMock.mock.calls[0][0]).toBe("http://localhost:8080/api/auth/me")
    expect(fetchMock.mock.calls[1][0]).toBe("http://localhost:8080/api/auth/csrf")
    expect(fetchMock.mock.calls[2][0]).toBe("http://localhost:8080/api/auth/register")
    expect(fetchMock.mock.calls[2][1]).toMatchObject({ credentials: "include", method: "POST" })
    expect(fetchMock.mock.calls[2][1]?.headers).toBeInstanceOf(Headers)
    expect(fetchMock.mock.calls[2][1]?.body).toBe(
      JSON.stringify({
        displayName: user.displayName,
        email: user.email,
        password: SECRET,
        termsAccepted: true,
        privacyPolicyAcknowledged: true,
        bornIn: { month: 1, year: 1990 },
      }),
    )
    expect(new Headers(fetchMock.mock.calls[2][1]?.headers).get("X-CSRF-TOKEN")).toBe(
      "registration-csrf",
    )
    expect(fetchMock.mock.calls[3][0]).toBe("http://localhost:8080/api/auth/csrf")
    expect(fetchMock.mock.calls[4][0]).toBe("http://localhost:8080/api/auth/me")
    expect(fetchMock.mock.calls[5][0]).toBe(
      "http://localhost:8080/api/auth/email-verification/status",
    )
  })

  it("routes restored pending sessions to verification without loading households", async () => {
    stubAuthFeatures(fetchMock, {
      google: false,
      passwordReset: false,
      emailVerification: true,
    })
    fetchMock
      .mockResolvedValueOnce(
        jsonResponse({ ...user, emailVerified: false, displayNamePersonalizationPending: true }),
      )
      .mockResolvedValueOnce(
        jsonResponse({
          email: user.email,
          emailVerified: false,
          codeExpiresAt: null,
          resendAvailableAt: null,
          deliveryState: "NONE",
        }),
      )

    render(<AppShell />)

    expect(
      await screen.findByRole("heading", { name: "Verify your email" }, { timeout: 3_000 }),
    ).toBeTruthy()
    expect(
      await screen.findByText(
        "No verification code is available yet. Request one below to continue.",
      ),
    ).toBeTruthy()
    expect(document.querySelector("main[class*='emailPage']")?.closest(".max-w-none")).toBeTruthy()
    expect(screen.queryByText(/A verification code was sent/)).toBeNull()
    expect(
      screen.queryByRole("heading", { name: "What should your housemates call you?" }),
    ).toBeNull()
    expect(fetchMock.mock.calls.some(([url]) => String(url).endsWith("/api/households"))).toBe(
      false,
    )
  })

  it("shows personalization after a new user's email is verified", async () => {
    stubAuthFeatures(fetchMock, {
      google: false,
      passwordReset: false,
      emailVerification: true,
    })
    let authMeCalls = 0
    fetchMock.mockImplementation(async (input) => {
      const url = String(input)
      if (url.endsWith("/api/auth/me")) {
        authMeCalls += 1
        return jsonResponse({
          ...user,
          emailVerified: authMeCalls > 1,
          displayNamePersonalizationPending: true,
        })
      }
      if (url.endsWith("/api/auth/email-verification/status")) {
        return jsonResponse({
          email: user.email,
          emailVerified: false,
          codeExpiresAt: null,
          resendAvailableAt: null,
          deliveryState: "SENT",
        })
      }
      if (url.endsWith("/api/auth/csrf")) {
        return jsonResponse({ token: "verify-token", headerName: "X-CSRF-TOKEN" })
      }
      if (url.endsWith("/api/auth/email-verification/verify")) {
        return new Response(null, { status: 204 })
      }
      if (url.endsWith("/api/households")) return jsonResponse([])
      return jsonResponse({}, 404)
    })

    render(<AppShell />)
    expect(
      await screen.findByRole("heading", { name: "Verify your email" }, { timeout: 3_000 }),
    ).toBeTruthy()
    expect(
      screen.queryByRole("heading", { name: "What should your housemates call you?" }),
    ).toBeNull()

    fireEvent.change(screen.getByLabelText("Six-digit code"), { target: { value: "123456" } })
    fireEvent.click(screen.getByRole("button", { name: "Verify email" }))

    expect(
      await screen.findByRole(
        "heading",
        { name: "What should your housemates call you?" },
        { timeout: 3_000 },
      ),
    ).toBeTruthy()
  })

  it("allows existing unverified users to load household data when verification is disabled", async () => {
    fetchMock.mockImplementation(async (input) => {
      if (String(input).endsWith("/api/auth/me"))
        return jsonResponse({ ...user, emailVerified: false })
      if (String(input).endsWith("/api/households"))
        return jsonResponse([
          {
            id: "existing-household",
            name: "Existing Home",
            timezone: "UTC",
            currentUserRole: "OWNER",
            createdAt: "2026-10-01T00:00:00Z",
          },
        ])
      return jsonResponse({}, 404)
    })

    render(<AppShell />)

    await waitFor(() => {
      expect(fetchMock.mock.calls.some(([url]) => String(url).endsWith("/api/households"))).toBe(
        true,
      )
    })
    expect(screen.queryByRole("heading", { name: "Verify your email" })).toBeNull()
  })

  it("shows safe duplicate-registration guidance and navigation", async () => {
    fetchMock
      .mockResolvedValueOnce(jsonResponse({}, 401))
      .mockResolvedValueOnce(jsonResponse({ token: "csrf", headerName: "X-CSRF-TOKEN" }))
      .mockResolvedValueOnce(
        jsonResponse({ message: "org.springframework.dao.InternalException" }, 409),
      )

    await openLogin()
    await fillAndSubmitRegistration()

    expect((await screen.findByRole("alert")).textContent).toContain(
      "Unable to complete registration with this email. If you've registered before, try signing in or recovering your account.",
    )
    // The duplicate-account actions and the footer link now share the sentence-case label.
    expect(screen.getAllByRole("button", { name: "Sign in" })).toHaveLength(2)
    expect(screen.getByRole("button", { name: "Forgot password" })).toBeTruthy()
    expect(screen.queryByText(/InternalException/)).toBeNull()
  })

  it("shows registration network failures without claiming duplicate credentials", async () => {
    fetchMock
      .mockResolvedValueOnce(jsonResponse({}, 401))
      .mockResolvedValueOnce(jsonResponse({ token: "csrf", headerName: "X-CSRF-TOKEN" }))
      .mockRejectedValueOnce(new TypeError("offline"))

    await openLogin()
    await fillAndSubmitRegistration()

    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      "Unable to connect to DirtyDuty. Please try again.",
    )
    expect(screen.queryByText(/already exists/i)).toBeNull()
  })

  it("logs in with credentials and fetches a fresh CSRF token before entering the app", async () => {
    fetchMock
      .mockResolvedValueOnce(jsonResponse({}, 401))
      .mockResolvedValueOnce(jsonResponse({ token: "pre-login-csrf", headerName: "X-CSRF-TOKEN" }))
      .mockResolvedValueOnce(jsonResponse(user))
      .mockResolvedValueOnce(jsonResponse({ token: "post-login-csrf", headerName: "X-CSRF-TOKEN" }))
      .mockResolvedValueOnce(jsonResponse(user))
      .mockResolvedValueOnce(jsonResponse([]))

    await openLogin()
    fireEvent.change(screen.getByLabelText("Email"), { target: { value: user.email } })
    fireEvent.change(screen.getByLabelText("Password"), { target: { value: SECRET } })
    fireEvent.click(screen.getByRole("button", { name: "Sign in" }))

    expect(await screen.findByText("Welcome!")).toBeTruthy()
    expect(fetchMock.mock.calls[2][0]).toBe("http://localhost:8080/api/auth/login")
    expect(fetchMock.mock.calls[2][1]).toMatchObject({
      method: "POST",
      credentials: "include",
      body: JSON.stringify({ email: user.email, password: SECRET }),
    })
    expect(new Headers(fetchMock.mock.calls[2][1]?.headers).get("X-CSRF-TOKEN")).toBe(
      "pre-login-csrf",
    )
    expect(fetchMock.mock.calls[3][0]).toBe("http://localhost:8080/api/auth/csrf")
    expect(fetchMock.mock.calls[4][0]).toBe("http://localhost:8080/api/auth/me")
    expect(fetchMock.mock.calls[4][1]).toMatchObject({ credentials: "include" })
    expect(fetchMock.mock.calls[5][0]).toBe("http://localhost:8080/api/households")
    expect(fetchMock).toHaveBeenCalledTimes(6)
  })

  it("reads a tapped phone alert's notification once the person has signed in", async () => {
    let signedIn = false
    fetchMock.mockImplementation(async (input: RequestInfo | URL) => {
      const url = String(input)
      if (url.endsWith("/api/auth/csrf")) {
        return jsonResponse({ token: crypto.randomUUID(), headerName: "X-CSRF-TOKEN" })
      }
      if (url.endsWith("/api/auth/login")) signedIn = true
      if (url.includes("/api/auth/")) return signedIn ? jsonResponse(user) : jsonResponse({}, 401)
      return jsonResponse([])
    })
    const alertReads = () =>
      fetchMock.mock.calls.filter(([url]) => String(url).endsWith("/api/notifications/n-1/read"))
    window.history.replaceState({}, "", "/?screen=my-chores&notificationId=n-1")

    await openLogin()
    fireEvent.change(screen.getByLabelText("Email"), { target: { value: user.email } })
    expect(alertReads()).toHaveLength(0)
    fireEvent.change(screen.getByLabelText("Password"), { target: { value: SECRET } })
    fireEvent.click(screen.getByRole("button", { name: "Sign in" }))

    await waitFor(() => expect(alertReads()).toHaveLength(1))
    expect(window.location.search).toBe("")
  })

  it("still reads it after Google sign-in has loaded the page again, and only once", async () => {
    let signedIn = false
    fetchMock.mockImplementation(async (input: RequestInfo | URL) => {
      const url = String(input)
      if (url.endsWith("/api/auth/csrf")) {
        return jsonResponse({ token: crypto.randomUUID(), headerName: "X-CSRF-TOKEN" })
      }
      if (url.includes("/api/auth/")) return signedIn ? jsonResponse(user) : jsonResponse({}, 401)
      return jsonResponse([])
    })
    const alertReads = () =>
      fetchMock.mock.calls.filter(([url]) => String(url).endsWith("/api/notifications/n-1/read"))
    window.history.replaceState({}, "", "/?screen=my-chores&notificationId=n-1")
    await openLogin()
    // Only the id (and when it was tapped) is kept, for this tab.
    const stored = () => Object.values({ ...sessionStorage }).join("\n")
    expect(stored()).toMatch(/^n-1 [\de.-]+$/m)

    for (let load = 0; load < 2; load += 1) {
      cleanup()
      signedIn = true
      window.history.replaceState({}, "", "/")
      render(<AppShell />)
      expect(await screen.findByText("Welcome!")).toBeTruthy()
      await waitFor(() => expect(alertReads()).toHaveLength(1))
    }
    expect(stored()).not.toContain("n-1")
  })

  it("shows generic credential failure for login 401 responses", async () => {
    fetchMock
      .mockResolvedValueOnce(jsonResponse({}, 401))
      .mockResolvedValueOnce(jsonResponse({ token: "csrf", headerName: "X-CSRF-TOKEN" }))
      .mockResolvedValueOnce(jsonResponse({ message: "private backend exception" }, 401))

    await openLogin()
    fireEvent.change(screen.getByLabelText("Email"), { target: { value: user.email } })
    fireEvent.change(screen.getByLabelText("Password"), { target: { value: "wrong" } })
    fireEvent.click(screen.getByRole("button", { name: "Sign in" }))

    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      "Invalid email or password",
    )
    expect(screen.queryByText(/private backend exception/)).toBeNull()
  })

  it("shows useful guidance when password sign-in is temporarily throttled", async () => {
    fetchMock
      .mockResolvedValueOnce(jsonResponse({}, 401))
      .mockResolvedValueOnce(jsonResponse({ token: "csrf", headerName: "X-CSRF-TOKEN" }))
      .mockResolvedValueOnce(jsonResponse({ message: "private throttle details" }, 429))

    await openLogin()
    fireEvent.change(screen.getByLabelText("Email"), { target: { value: user.email } })
    fireEvent.change(screen.getByLabelText("Password"), { target: { value: "wrong" } })
    fireEvent.click(screen.getByRole("button", { name: "Sign in" }))

    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      "Too many sign-in attempts. Please wait and try again, or reset your password.",
    )
    expect(screen.queryByText(/private throttle details/)).toBeNull()
  })

  it("shows a network error instead of invalid credentials when login cannot reach the backend", async () => {
    fetchMock
      .mockResolvedValueOnce(jsonResponse({}, 401))
      .mockResolvedValueOnce(jsonResponse({ token: "csrf", headerName: "X-CSRF-TOKEN" }))
      .mockRejectedValueOnce(new TypeError("offline"))

    await openLogin()
    fireEvent.change(screen.getByLabelText("Email"), { target: { value: user.email } })
    fireEvent.change(screen.getByLabelText("Password"), { target: { value: "password" } })
    fireEvent.click(screen.getByRole("button", { name: "Sign in" }))

    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      "Unable to connect to DirtyDuty. Please try again.",
    )
    expect(screen.queryByText("Invalid email or password")).toBeNull()
  })

  it("shows only enabled provider and password-reset options", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}, 401))
    stubAuthFeatures(fetchMock, {
      google: true,
      passwordReset: true,
      emailVerification: false,
    })
    await openLogin()

    expect(screen.getByRole("button", { name: "Continue with Google" })).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Forgot password?" }))
    expect(document.querySelector(".max-w-none")).toBeTruthy()
  })

  it("shows Google sign-in on registration when the provider is enabled", async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}, 401))
    stubAuthFeatures(fetchMock, {
      google: true,
      passwordReset: false,
      emailVerification: false,
    })
    await openLogin()

    fireEvent.click(screen.getByRole("button", { name: "Sign up" }))
    expect(await screen.findByRole("button", { name: "Continue with Google" })).toBeTruthy()
    expect(document.querySelector(".max-w-none")).toBeTruthy()
  })

  it("requires the existing password before linking a Google email collision", async () => {
    fetchMock
      .mockResolvedValueOnce(jsonResponse({}, 401))
      .mockResolvedValueOnce(jsonResponse({ token: "link-csrf", headerName: "X-CSRF-TOKEN" }))
      .mockResolvedValueOnce(new Response(null, { status: 204 }))
      .mockResolvedValueOnce(jsonResponse({ token: "fresh-csrf", headerName: "X-CSRF-TOKEN" }))
      .mockResolvedValueOnce(jsonResponse(user))
      .mockResolvedValueOnce(jsonResponse([]))
    window.history.replaceState({}, "", "/?auth=google-link-required")
    stubAuthFeatures(fetchMock, {
      google: true,
      passwordReset: false,
      emailVerification: false,
    })

    render(<AppShell />)
    expect(
      await screen.findByRole("button", { name: "Sign in and link Google" }, { timeout: 3_000 }),
    ).toBeTruthy()
    fireEvent.change(screen.getByLabelText("Password"), {
      target: { value: SECRET },
    })
    fireEvent.click(screen.getByRole("button", { name: "Sign in and link Google" }))

    expect(await screen.findByText("Welcome!")).toBeTruthy()
    const linkRequest = fetchMock.mock.calls.find(
      ([url]) => url === "http://localhost:8080/api/auth/google/link",
    )
    expect(linkRequest?.[1]).toMatchObject({
      method: "POST",
      body: JSON.stringify({ password: SECRET }),
    })
    window.history.replaceState({}, "", "/")
  })

  it("confirms password reset with the fragment token and removes it from browser history", async () => {
    const token = generatedResetToken()
    resetServer()
    window.history.replaceState({}, "", `/reset-password#token=${token}`)
    stubAuthFeatures(fetchMock)

    render(<AppShell initialScreen="reset-password" />)
    expect(
      await screen.findByRole("button", { name: "Update password" }, { timeout: 3_000 }),
    ).toBeTruthy()
    expect(document.querySelector(".max-w-none")).toBeTruthy()
    await waitFor(() => expect(window.location.hash).toBe(""))
    // Checked first, without using it up.
    expect(requestsTo("/api/auth/password-reset/check")[0][1]).toMatchObject({
      method: "POST",
      body: JSON.stringify({ token }),
    })
    fireEvent.change(screen.getByLabelText("New password"), {
      target: { value: NEW_SECRET },
    })
    fireEvent.change(screen.getByLabelText("Confirm new password"), {
      target: { value: NEW_SECRET },
    })
    fireEvent.click(screen.getByRole("button", { name: "Update password" }))

    expect(await screen.findByText("Password updated")).toBeTruthy()
    const confirm = requestsTo("/api/auth/password-reset/confirm")
    expect(confirm).toHaveLength(1)
    expect(confirm[0][1]).toMatchObject({
      method: "POST",
      body: JSON.stringify({ token, newPassword: NEW_SECRET }),
    })
    expect(window.sessionStorage.getItem("password-reset-token")).toBeNull()
    window.history.replaceState({}, "", "/")
  })

  it("keeps the link for the tab after a reload, and a newly opened link wins", async () => {
    const older = generatedResetToken()
    const newer = generatedResetToken()
    window.sessionStorage.setItem("password-reset-token", older)
    resetServer()
    stubAuthFeatures(fetchMock)

    // Reloaded without the fragment: the kept link is used.
    window.history.replaceState({}, "", "/reset-password")
    const first = render(<AppShell initialScreen="reset-password" />)
    await screen.findByRole("button", { name: "Update password" }, { timeout: 3_000 })
    expect(requestsTo("/api/auth/password-reset/check").at(-1)?.[1]?.body).toBe(
      JSON.stringify({ token: older }),
    )
    first.unmount()

    // A new link opened in the same tab replaces it.
    window.history.replaceState({}, "", `/reset-password#token=${newer}`)
    render(<AppShell initialScreen="reset-password" />)
    await screen.findByRole("button", { name: "Update password" }, { timeout: 3_000 })
    expect(requestsTo("/api/auth/password-reset/check").at(-1)?.[1]?.body).toBe(
      JSON.stringify({ token: newer }),
    )
    expect(window.sessionStorage.getItem("password-reset-token")).toBe(newer)
    window.sessionStorage.clear()
    window.history.replaceState({}, "", "/")
  })

  it("validates reset password length before sending the token", async () => {
    resetServer()
    window.history.replaceState({}, "", `/reset-password#token=${generatedResetToken()}`)
    stubAuthFeatures(fetchMock)

    render(<AppShell initialScreen="reset-password" />)
    await screen.findByRole("button", { name: "Update password" }, { timeout: 3_000 })
    fireEvent.change(screen.getByLabelText("New password"), { target: { value: "short" } })
    fireEvent.change(screen.getByLabelText("Confirm new password"), {
      target: { value: "short" },
    })
    fireEvent.click(screen.getByRole("button", { name: "Update password" }))

    const alert = await screen.findByRole("alert")
    expect(alert.textContent).toContain("between 12 and 128")
    await waitFor(() => expect(document.activeElement).toBe(alert))
    expect(requestsTo("/api/auth/password-reset/confirm")).toHaveLength(0)
    window.sessionStorage.clear()
    window.history.replaceState({}, "", "/")
  })

  it("says an expired link has expired before asking for a password, and offers a new one", async () => {
    resetServer({ valid: false })
    window.history.replaceState({}, "", `/reset-password#token=${generatedResetToken()}`)
    stubAuthFeatures(fetchMock, { google: false, passwordReset: true, emailVerification: false })

    render(<AppShell initialScreen="reset-password" />)
    expect(
      await screen.findByRole("heading", { name: "This link has expired" }, { timeout: 3_000 }),
    ).toBeTruthy()
    expect(screen.queryByLabelText("New password")).toBeNull()
    expect(window.sessionStorage.getItem("password-reset-token")).toBeNull()

    fireEvent.click(screen.getByRole("button", { name: "Send a new link" }))
    expect(await screen.findByRole("heading", { name: "Reset your password" })).toBeTruthy()
    expect(window.location.pathname).toBe("/login")
    window.history.replaceState({}, "", "/")
  })

  it("switches to the expired state when the reset itself says the link is no good", async () => {
    resetServer({ confirm: jsonResponse({ message: "invalid" }, 400) })
    window.history.replaceState({}, "", `/reset-password#token=${generatedResetToken()}`)
    stubAuthFeatures(fetchMock)

    render(<AppShell initialScreen="reset-password" />)
    await screen.findByRole("button", { name: "Update password" }, { timeout: 3_000 })
    fireEvent.change(screen.getByLabelText("New password"), {
      target: { value: NEW_SECRET },
    })
    fireEvent.change(screen.getByLabelText("Confirm new password"), {
      target: { value: NEW_SECRET },
    })
    fireEvent.click(screen.getByRole("button", { name: "Update password" }))

    expect(await screen.findByRole("heading", { name: "This link has expired" })).toBeTruthy()
    expect(screen.getByRole("button", { name: "Send a new link" })).toBeTruthy()
    window.history.replaceState({}, "", "/")
  })

  it("keeps a good link when the reset is rate limited, and lets it be retried", async () => {
    resetServer()
    const server = fetchMock.getMockImplementation()!
    let confirms = 0
    fetchMock.mockImplementation(async (input, init) => {
      if (String(input).endsWith("/api/auth/password-reset/confirm") && confirms++ === 0) {
        return jsonResponse({ message: "Too many attempts." }, 429)
      }
      return server(input, init)
    })
    const token = generatedResetToken()
    window.history.replaceState({}, "", `/reset-password#token=${token}`)
    stubAuthFeatures(fetchMock)

    render(<AppShell initialScreen="reset-password" />)
    await screen.findByRole("button", { name: "Update password" }, { timeout: 3_000 })
    fireEvent.change(screen.getByLabelText("New password"), { target: { value: NEW_SECRET } })
    fireEvent.change(screen.getByLabelText("Confirm new password"), {
      target: { value: NEW_SECRET },
    })
    fireEvent.click(screen.getByRole("button", { name: "Update password" }))

    const alert = await screen.findByRole("alert")
    expect(alert.textContent).toBe("Too many attempts. Please wait a few minutes and try again.")
    expect(screen.queryByRole("heading", { name: "This link has expired" })).toBeNull()
    expect(window.sessionStorage.getItem("password-reset-token")).toBe(token)

    fireEvent.click(screen.getByRole("button", { name: "Update password" }))
    expect(await screen.findByRole("heading", { name: "Password updated" })).toBeTruthy()
    const sent = requestsTo("/api/auth/password-reset/confirm").map(([, init]) =>
      JSON.parse(String(init?.body)),
    )
    expect(sent).toHaveLength(2)
    expect(sent[1].token).toBe(token)
    window.sessionStorage.clear()
    window.history.replaceState({}, "", "/")
  })

  it("moves the address bar to /login on Back to sign in", async () => {
    resetServer()
    window.history.replaceState({}, "", `/reset-password#token=${generatedResetToken()}`)
    stubAuthFeatures(fetchMock)

    render(<AppShell initialScreen="reset-password" />)
    await screen.findByRole("button", { name: "Update password" }, { timeout: 3_000 })
    fireEvent.click(screen.getByRole("button", { name: "Back to sign in" }))

    expect(await screen.findByRole("button", { name: "Sign in" })).toBeTruthy()
    expect(window.location.pathname).toBe("/login")
    window.sessionStorage.clear()
    window.history.replaceState({}, "", "/")
  })

  it("shows the distinct same-password reset validation response", async () => {
    resetServer({
      confirm: jsonResponse(
        { message: "Your new password must be different from your current password." },
        400,
      ),
    })
    window.history.replaceState({}, "", `/reset-password#token=${generatedResetToken()}`)
    stubAuthFeatures(fetchMock)

    render(<AppShell initialScreen="reset-password" />)
    await screen.findByRole("button", { name: "Update password" }, { timeout: 3_000 })
    fireEvent.change(screen.getByLabelText("New password"), {
      target: { value: CURRENT_SECRET },
    })
    fireEvent.change(screen.getByLabelText("Confirm new password"), {
      target: { value: CURRENT_SECRET },
    })
    fireEvent.click(screen.getByRole("button", { name: "Update password" }))

    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      "Your new password must be different from your current password.",
    )
    window.sessionStorage.clear()
    window.history.replaceState({}, "", "/")
  })
})

describe("app shell full-page states", () => {
  const callsTo = (path: string) =>
    fetchMock.mock.calls.filter(([input]) => String(input).endsWith(path)).length

  async function waitForSplashToFinish() {
    await waitFor(
      () => expect(screen.queryByRole("status", { name: "Starting DirtyDuty" })).toBeNull(),
      { timeout: 3_000 },
    )
  }

  beforeEach(() => {
    fetchMock.mockReset()
    stubAuthFeatures(fetchMock)
    clearCsrfToken()
    localStorage.setItem("dirtyduty-theme", "dark")
  })

  afterEach(() => {
    cleanup()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
    clearCsrfToken()
    localStorage.clear()
    window.history.replaceState({}, "", "/")
  })

  it("shows a themed, announced loading state while the session is restored", async () => {
    let resolveMe!: (response: Response) => void
    fetchMock.mockImplementation((input) => {
      if (String(input).endsWith("/api/auth/me"))
        return new Promise((resolve) => (resolveMe = resolve))
      if (String(input).endsWith("/api/households")) return Promise.resolve(jsonResponse([]))
      return Promise.resolve(jsonResponse({}, 404))
    })

    render(<AppShell />)

    const loading = screen.getByText("Loading…").closest('[role="status"]')
    expect(loading).toBeTruthy()
    expect(loading?.className).not.toContain("bg-white")
    // Branded like the sign-up screens, and in the saved theme.
    expect(document.querySelectorAll("[data-brand-header]")).toHaveLength(1)
    await waitFor(() => expect(document.documentElement.dataset.theme).toBe("dark"))
    expect(document.documentElement.classList.contains("dark")).toBe(true)
    expect(callsTo("/api/households")).toBe(0)

    resolveMe(jsonResponse(user))
    expect(
      await screen.findByRole("heading", { name: "Welcome!" }, { timeout: 3_000 }),
    ).toBeTruthy()
  })

  it("says it can't reach DirtyDuty when there's no answer at all, and retries", async () => {
    let meAttempts = 0
    fetchMock.mockImplementation(async (input) => {
      if (String(input).endsWith("/api/auth/me")) {
        meAttempts += 1
        if (meAttempts === 1) throw new TypeError("offline")
        return jsonResponse(user)
      }
      if (String(input).endsWith("/api/households")) return jsonResponse([])
      return jsonResponse({}, 404)
    })

    render(<AppShell />)
    await waitForSplashToFinish()

    const title = screen.getByRole("heading", { level: 1, name: "Can’t reach DirtyDuty" })
    expect(title.className).toContain(statusStyles.title)
    expect(screen.getByRole("alert").textContent).toContain("Check your connection and try again.")
    expect(screen.queryByText(/verify your session/)).toBeNull()
    expect(document.querySelectorAll("[data-brand-header]")).toHaveLength(1)
    expect(document.documentElement.classList.contains("dark")).toBe(true)

    const retry = screen.getByRole("button", { name: "Try again" })
    expect(retry.className).toContain(authStyles.primaryButton)
    expect(retry.getAttribute("type")).toBe("button")
    retry.focus()
    expect(document.activeElement).toBe(retry)
    expect(callsTo("/api/households")).toBe(0)

    fireEvent.click(retry)

    expect(
      await screen.findByRole("heading", { name: "Welcome!" }, { timeout: 3_000 }),
    ).toBeTruthy()
    expect(callsTo("/api/auth/me")).toBe(2)
    expect(callsTo("/api/households")).toBe(1)
  })

  it("offline at the start: opens the asked-for screen once the connection is back", async () => {
    window.history.replaceState({}, "", "/?screen=help-support")
    let meAttempts = 0
    fetchMock.mockImplementation(async (input) => {
      if (String(input).endsWith("/api/auth/me")) {
        meAttempts += 1
        if (meAttempts === 1) throw new TypeError("offline")
        return jsonResponse(user)
      }
      if (String(input).endsWith("/api/households")) {
        return jsonResponse([
          {
            id: "home-1",
            name: "Apartment 305",
            timezone: "America/Sao_Paulo",
            currentUserRole: "OWNER",
            createdAt: "2026-09-25T12:00:00Z",
          },
        ])
      }
      return jsonResponse({}, 404)
    })

    render(<AppShell />)
    await waitForSplashToFinish()
    fireEvent.click(screen.getByRole("button", { name: "Try again" }))

    expect(await screen.findByRole("heading", { name: "Help & support" })).toBeTruthy()
    expect(callsTo("/api/households")).toBe(1)
  })

  it("keeps the session message when the server answers but can't confirm the session", async () => {
    fetchMock.mockImplementation(async (input) => {
      if (String(input).endsWith("/api/auth/me")) return jsonResponse({}, 500)
      return jsonResponse({}, 404)
    })

    render(<AppShell />)
    await waitForSplashToFinish()

    expect(screen.getByRole("alert").querySelector("p")?.textContent).toBe(
      "Unable to verify your session. Please try again.",
    )
    expect(screen.queryByText("Can’t reach DirtyDuty")).toBeNull()
    const title = screen.getByRole("heading", { level: 1, name: "Something went wrong" })
    expect(title.className).toContain(statusStyles.title)
    expect(document.querySelectorAll("[data-brand-header]")).toHaveLength(1)
    expect(screen.getByRole("button", { name: "Try again" })).toBeTruthy()
  })

  it("shows a themed loading state while households load for an authenticated user", async () => {
    let resolveHouseholds!: (response: Response) => void
    fetchMock.mockImplementation((input) => {
      if (String(input).endsWith("/api/auth/me")) return Promise.resolve(jsonResponse(user))
      if (String(input).endsWith("/api/households"))
        return new Promise((resolve) => (resolveHouseholds = resolve))
      return Promise.resolve(jsonResponse({}, 404))
    })

    render(<AppShell />)

    await waitFor(() => expect(callsTo("/api/households")).toBe(1))
    const loading = screen.getByText("Loading…").closest('[role="status"]')
    expect(loading).toBeTruthy()
    expect(loading?.className).not.toContain("bg-white")
    expect(document.documentElement.classList.contains("dark")).toBe(true)

    resolveHouseholds(jsonResponse([]))
    expect(
      await screen.findByRole("heading", { name: "Welcome!" }, { timeout: 3_000 }),
    ).toBeTruthy()
  })

  it("shows the household error in the saved theme and retries with refreshHouseholds", async () => {
    let householdAttempts = 0
    fetchMock.mockImplementation(async (input) => {
      if (String(input).endsWith("/api/auth/me")) return jsonResponse(user)
      if (String(input).endsWith("/api/households")) {
        householdAttempts += 1
        if (householdAttempts === 1) throw new TypeError("offline")
        return jsonResponse([])
      }
      return jsonResponse({}, 404)
    })

    render(<AppShell />)
    await waitForSplashToFinish()

    const alert = screen.getByRole("alert")
    expect(alert.textContent).toContain("Unable to connect to DirtyDuty")
    const title = screen.getByRole("heading", { level: 1, name: "Something went wrong" })
    expect(title.className).toContain(statusStyles.title)
    expect(screen.queryByText("Can’t reach DirtyDuty")).toBeNull()
    expect(document.documentElement.classList.contains("dark")).toBe(true)

    const retry = screen.getByRole("button", { name: "Try again" })
    expect(retry.getAttribute("type")).toBe("button")
    retry.focus()
    expect(document.activeElement).toBe(retry)

    fireEvent.click(retry)

    expect(
      await screen.findByRole("heading", { name: "Welcome!" }, { timeout: 3_000 }),
    ).toBeTruthy()
    expect(callsTo("/api/auth/me")).toBe(1)
    expect(callsTo("/api/households")).toBe(2)
  })
})
