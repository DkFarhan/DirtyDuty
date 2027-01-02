// @vitest-environment jsdom

import {
  act,
  cleanup,
  fireEvent,
  render,
  renderHook,
  screen,
  waitFor,
} from "@testing-library/react"
import { useState } from "react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { forgetAgeRefusal, wasAgeRefused } from "./age-refusal"
import { AuthProvider, useAuth } from "./auth-context"
import {
  ApiError,
  api,
  clearCsrfToken,
  currentAuthGeneration,
  getCsrfToken,
  setReviewDueHandler,
} from "./api"
import { readLastSignIn, rememberLastSignIn } from "./last-sign-in"
import { notificationApi } from "@/lib/notifications/api"
import { removeBrowserPushSubscription } from "@/lib/notifications/push"

// The real module, with only the network calls replaced.
vi.mock("./api", async (importOriginal) => ({
  ...(await importOriginal<typeof import("./api")>()),
  api: { get: vi.fn(), post: vi.fn() },
  clearCsrfToken: vi.fn(),
  getCsrfToken: vi.fn(),
  setSessionEndedHandler: vi.fn(),
  setReviewDueHandler: vi.fn(),
  currentAuthGeneration: vi.fn(() => 0),
}))

vi.mock("@/lib/notifications/api", () => ({
  notificationApi: { unsubscribePush: vi.fn() },
}))

vi.mock("@/lib/notifications/push", () => ({
  removeBrowserPushSubscription: vi.fn(),
}))

const user = {
  userId: "user-1",
  displayName: "Browser User",
  email: "user@example.com",
  emailVerified: false,
  hasPassword: true,
  authProviders: ["PASSWORD"],
}

function Probe() {
  const [operation, setOperation] = useState("none")
  const auth = useAuth()
  return (
    <div>
      <span data-testid="loading">{String(auth.isLoading)}</span>
      <span data-testid="authenticated">{String(auth.isAuthenticated)}</span>
      <span data-testid="user">{auth.user?.email ?? "none"}</span>
      <span data-testid="review-due">{String(auth.user?.legalAcceptanceRequired === true)}</span>
      <span data-testid="error">{auth.authError ?? "none"}</span>
      <span data-testid="notice">{auth.authNotice ?? "none"}</span>
      <span data-testid="operation">{operation}</span>
      <button
        onClick={() =>
          void auth.login("user@example.com", "password").then(
            () => setOperation("success"),
            () => setOperation("error"),
          )
        }
      >
        Login
      </button>
      <button
        onClick={() =>
          void auth
            .register({
              displayName: "Browser User",
              email: "user@example.com",
              password: "password",
              termsAccepted: true,
              privacyPolicyAcknowledged: true,
              bornIn: { month: 1, year: 1990 },
            })
            .then(
              () => setOperation("success"),
              () => setOperation("error"),
            )
        }
      >
        Register
      </button>
      <button
        onClick={() =>
          void auth.logout().then(
            () => setOperation("success"),
            () => setOperation("error"),
          )
        }
      >
        Logout
      </button>
      <button
        onClick={() =>
          void auth.completeLegalAcceptance().then(
            () => setOperation("success"),
            () => setOperation("error"),
          )
        }
      >
        Complete legal acceptance
      </button>
      <button
        onClick={() =>
          void auth.changePassword("old-password", "new-password").then(
            () => setOperation("success"),
            () => setOperation("error"),
          )
        }
      >
        Change password
      </button>
      <button
        onClick={() =>
          void auth.deleteAccount("password", "user@example.com").then(
            () => setOperation("success"),
            () => setOperation("error"),
          )
        }
      >
        Delete account
      </button>
    </div>
  )
}

function renderAuth() {
  return render(
    <AuthProvider>
      <Probe />
    </AuthProvider>,
  )
}

describe("AuthProvider", () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(api.get).mockImplementation(async <T,>(path: string) => {
      if (path === "/api/auth/providers") {
        return { google: false, passwordReset: false } as T
      }
      throw new ApiError("offline", null, "network")
    })
    vi.mocked(removeBrowserPushSubscription).mockReset()
    vi.mocked(notificationApi.unsubscribePush).mockReset()
    clearCsrfToken()
  })

  afterEach(() => {
    cleanup()
  })

  it("restores an authenticated user from /me", async () => {
    vi.mocked(api.get).mockResolvedValueOnce(user)

    renderAuth()

    await waitFor(() => expect(screen.getByTestId("loading").textContent).toBe("false"))
    expect(screen.getByTestId("authenticated").textContent).toBe("true")
    expect(screen.getByTestId("user").textContent).toBe("user@example.com")
  })

  it("keeps auth loading until /me restoration settles", async () => {
    let resolveMe!: (value: typeof user) => void
    vi.mocked(api.get).mockReturnValueOnce(
      new Promise((resolve) => {
        resolveMe = resolve
      }),
    )

    renderAuth()

    expect(screen.getByTestId("loading").textContent).toBe("true")
    expect(screen.getByTestId("authenticated").textContent).toBe("false")
    resolveMe(user)
    await waitFor(() => expect(screen.getByTestId("loading").textContent).toBe("false"))
    expect(screen.getByTestId("authenticated").textContent).toBe("true")
  })

  it("shows the review in an open app once its calls are refused for new policies", async () => {
    let policiesChanged = false
    vi.mocked(api.get).mockImplementation(async (path) =>
      path === "/api/auth/me" ? { ...user, legalAcceptanceRequired: policiesChanged } : {},
    )
    renderAuth()
    await waitFor(() => expect(screen.getByTestId("loading").textContent).toBe("false"))
    expect(screen.getByTestId("review-due").textContent).toBe("false")

    policiesChanged = true
    const refused = vi.mocked(setReviewDueHandler).mock.lastCall![0]!
    const asked = () =>
      vi.mocked(api.get).mock.calls.filter(([path]) => path === "/api/auth/me").length
    const before = asked()
    // A screen's calls are refused together: the account is asked for once.
    refused()
    refused()

    await waitFor(() => expect(screen.getByTestId("review-due").textContent).toBe("true"))
    expect(asked()).toBe(before + 1)
    expect(screen.getByTestId("authenticated").textContent).toBe("true")
    // Nothing more to ask while the review is on screen.
    expect(vi.mocked(setReviewDueHandler).mock.lastCall![0]).toBeNull()
  })

  it("treats a 401 from /me as unauthenticated", async () => {
    vi.mocked(api.get).mockRejectedValueOnce(
      new ApiError("Invalid email or password", 401, "unauthenticated"),
    )

    renderAuth()

    await waitFor(() => expect(screen.getByTestId("loading").textContent).toBe("false"))
    expect(screen.getByTestId("authenticated").textContent).toBe("false")
    expect(screen.getByTestId("error").textContent).toBe("none")
  })

  it("tells a network failure (no answer) apart from unauthenticated state", async () => {
    vi.mocked(api.get).mockRejectedValueOnce(new ApiError("offline", null, "network"))

    renderAuth()

    await waitFor(() => expect(screen.getByTestId("error").textContent).not.toBe("none"))
    expect(screen.getByTestId("authenticated").textContent).toBe("false")
    expect(screen.getByTestId("error").textContent).toBe("Check your connection and try again.")
  })

  it("stays open once a retry worked, also when the start's other request ends later", async () => {
    let providersEnd: (answer: unknown) => void = () => undefined
    let tries = 0
    vi.mocked(api.get).mockImplementation(((path: string) => {
      if (path === "/api/auth/providers") {
        return new Promise<unknown>((done) => (providersEnd = done))
      }
      tries++
      return tries === 1
        ? Promise.reject(new ApiError("proxy", 502, "server"))
        : Promise.resolve(user)
    }) as typeof api.get)
    renderAuth()
    await waitFor(() => expect(screen.getByTestId("error").textContent).not.toBe("none"))

    fireEvent(document, new Event("visibilitychange"))
    await waitFor(() => expect(screen.getByTestId("error").textContent).toBe("none"))
    await act(async () =>
      providersEnd({ google: false, passwordReset: false, emailVerification: false }),
    )

    expect(screen.getByTestId("error").textContent).toBe("none")
    expect(screen.getByTestId("authenticated").textContent).toBe("true")
  })

  it.each([502, 503, 504, 522])(
    "says the app can't be reached when only the proxy answers (%i)",
    async (status) => {
      vi.mocked(api.get).mockRejectedValueOnce(new ApiError("proxy", status, "server"))

      renderAuth()

      await waitFor(() =>
        expect(screen.getByTestId("error").textContent).toBe(
          "Check your connection and try again.",
        ),
      )
      expect(screen.getByTestId("authenticated").textContent).toBe("false")
    },
  )

  it("keeps the session message when the server answers with a failure", async () => {
    vi.mocked(api.get).mockRejectedValueOnce(new ApiError("server", 500, "server"))

    renderAuth()

    await waitFor(() => expect(screen.getByTestId("error").textContent).not.toBe("none"))
    expect(screen.getByTestId("authenticated").textContent).toBe("false")
    expect(screen.getByTestId("error").textContent).toBe(
      "Unable to verify your session. Please try again.",
    )
  })

  it("sets the user and fetches fresh CSRF after successful login", async () => {
    vi.mocked(api.get)
      .mockRejectedValueOnce(new ApiError("anonymous", 401, "unauthenticated"))
      .mockResolvedValueOnce({ google: false, passwordReset: false })
      .mockResolvedValueOnce(user)
    vi.mocked(api.post).mockResolvedValueOnce(undefined)
    vi.mocked(getCsrfToken).mockResolvedValueOnce({
      token: "fresh-token",
      headerName: "X-CSRF-TOKEN",
    })

    renderAuth()
    await waitFor(() => expect(screen.getByTestId("loading").textContent).toBe("false"))
    fireEvent.click(screen.getByRole("button", { name: "Login" }))

    await waitFor(() => expect(screen.getByTestId("authenticated").textContent).toBe("true"))
    expect(getCsrfToken).toHaveBeenCalledOnce()
    expect(vi.mocked(api.post).mock.invocationCallOrder[0]).toBeLessThan(
      vi.mocked(getCsrfToken).mock.invocationCallOrder[0],
    )
    expect(api.post).toHaveBeenCalledWith("/api/auth/login", {
      email: "user@example.com",
      password: "password",
    })
    expect(api.get).toHaveBeenNthCalledWith(3, "/api/auth/me")
  })

  it("registers and refreshes the newly authenticated pending user", async () => {
    vi.mocked(api.get)
      .mockRejectedValueOnce(new ApiError("anonymous", 401, "unauthenticated"))
      .mockResolvedValueOnce({ google: false, passwordReset: false })
      .mockResolvedValueOnce(user)
    vi.mocked(api.post).mockResolvedValueOnce(user)
    vi.mocked(getCsrfToken).mockResolvedValueOnce({
      token: "registration-token",
      headerName: "X-CSRF-TOKEN",
    })

    renderAuth()
    await waitFor(() => expect(screen.getByTestId("loading").textContent).toBe("false"))
    fireEvent.click(screen.getByRole("button", { name: "Register" }))

    await waitFor(() => expect(screen.getByTestId("operation").textContent).toBe("success"))
    expect(api.post).toHaveBeenCalledWith("/api/auth/register", {
      displayName: "Browser User",
      email: "user@example.com",
      password: "password",
      termsAccepted: true,
      privacyPolicyAcknowledged: true,
      bornIn: { month: 1, year: 1990 },
    })
    expect(getCsrfToken).toHaveBeenCalledOnce()
    expect(api.get).toHaveBeenNthCalledWith(3, "/api/auth/me")
    expect(screen.getByTestId("authenticated").textContent).toBe("true")
  })

  it("submits affirmative legal acknowledgements without client-supplied versions", async () => {
    vi.mocked(api.get)
      .mockResolvedValueOnce(user)
      .mockResolvedValueOnce({ google: false, passwordReset: false })
      .mockResolvedValueOnce(user)
    vi.mocked(api.post).mockResolvedValueOnce(undefined)

    renderAuth()
    await waitFor(() => expect(screen.getByTestId("authenticated").textContent).toBe("true"))
    fireEvent.click(screen.getByRole("button", { name: "Complete legal acceptance" }))

    await waitFor(() => expect(screen.getByTestId("operation").textContent).toBe("success"))
    expect(api.post).toHaveBeenCalledWith("/api/auth/legal-acceptance", {
      userId: user.userId,
      termsAccepted: true,
      privacyPolicyAcknowledged: true,
    })
    expect(api.get).toHaveBeenCalledWith("/api/auth/me")
  })

  it("forgets a new account the server deleted because they are under 13", async () => {
    vi.mocked(api.get).mockResolvedValueOnce(user)
    vi.mocked(api.post).mockRejectedValueOnce(
      new ApiError("Refused", 403, "forbidden", { error: "AGE_REQUIREMENT" }),
    )
    renderAuth()
    await waitFor(() => expect(screen.getByTestId("authenticated").textContent).toBe("true"))
    fireEvent.click(screen.getByRole("button", { name: "Complete legal acceptance" }))

    await waitFor(() => expect(screen.getByTestId("authenticated").textContent).toBe("false"))
    expect(wasAgeRefused()).toBe(true)
    forgetAgeRefusal()
  })

  it("keeps an existing account signed in, locked, when they say they are under 13", async () => {
    vi.mocked(api.get).mockResolvedValueOnce(user)
    vi.mocked(api.post).mockRejectedValueOnce(
      new ApiError("Refused", 403, "forbidden", { error: "AGE_REFUSED" }),
    )
    renderAuth()
    await waitFor(() => expect(screen.getByTestId("authenticated").textContent).toBe("true"))
    fireEvent.click(screen.getByRole("button", { name: "Complete legal acceptance" }))

    await waitFor(() => expect(screen.getByTestId("operation").textContent).toBe("error"))
    expect(screen.getByTestId("authenticated").textContent).toBe("true")
    expect(wasAgeRefused()).toBe(false)
  })

  it.each(["AGE_REFUSED", "AGE_REQUIREMENT"])(
    "ignores a late %s from an earlier session",
    async (error) => {
      vi.mocked(api.get).mockResolvedValueOnce(user)
      vi.mocked(api.post).mockImplementationOnce(async () => {
        vi.mocked(currentAuthGeneration).mockReturnValue(1)
        throw new ApiError("Refused", 403, "forbidden", { error })
      })
      renderAuth()
      await waitFor(() => expect(screen.getByTestId("authenticated").textContent).toBe("true"))
      fireEvent.click(screen.getByRole("button", { name: "Complete legal acceptance" }))

      await waitFor(() => expect(screen.getByTestId("operation").textContent).toBe("success"))
      expect(screen.getByTestId("authenticated").textContent).toBe("true")
      vi.mocked(currentAuthGeneration).mockReturnValue(0)
      forgetAgeRefusal()
    },
  )

  it("doesn't bring back an account whose session ended while it was being checked", async () => {
    vi.mocked(api.get).mockImplementation(async (path) => {
      if (path !== "/api/auth/me") return { google: false, passwordReset: false }
      vi.mocked(currentAuthGeneration).mockReturnValue(1)
      return user
    })
    renderAuth()
    await waitFor(() => expect(screen.getByTestId("loading").textContent).toBe("false"))
    expect(screen.getByTestId("authenticated").textContent).toBe("false")
    vi.mocked(currentAuthGeneration).mockReturnValue(0)
  })

  it("shows the review of the account that is signed in now when it isn't the one asked", async () => {
    vi.mocked(api.get)
      .mockResolvedValueOnce(user)
      .mockResolvedValueOnce({ google: false, passwordReset: false })
      .mockResolvedValueOnce({ ...user, userId: "someone-else" })
    vi.mocked(api.post).mockRejectedValueOnce(new ApiError("Other account", 409, "conflict"))
    renderAuth()
    await waitFor(() => expect(screen.getByTestId("authenticated").textContent).toBe("true"))
    fireEvent.click(screen.getByRole("button", { name: "Complete legal acceptance" }))

    await waitFor(() => expect(screen.getByTestId("operation").textContent).toBe("error"))
    expect(vi.mocked(api.get).mock.calls.filter(([path]) => path === "/api/auth/me")).toHaveLength(
      2,
    )
  })

  it("clears authenticated state only after the backend confirms logout", async () => {
    vi.mocked(api.get).mockResolvedValueOnce(user)
    let resolveLogout!: () => void
    vi.mocked(api.post).mockReturnValueOnce(
      new Promise((resolve) => {
        resolveLogout = () => resolve(undefined)
      }),
    )

    renderAuth()
    await waitFor(() => expect(screen.getByTestId("authenticated").textContent).toBe("true"))
    vi.mocked(clearCsrfToken).mockClear()
    fireEvent.click(screen.getByRole("button", { name: "Logout" }))

    expect(screen.getByTestId("authenticated").textContent).toBe("true")
    expect(clearCsrfToken).not.toHaveBeenCalled()
    resolveLogout()

    await waitFor(() => expect(screen.getByTestId("authenticated").textContent).toBe("false"))
    expect(api.post).toHaveBeenCalledWith("/api/auth/logout")
    expect(clearCsrfToken).toHaveBeenCalledOnce()
  })

  it("cleans up the current browser subscription before logout and ignores cleanup failures", async () => {
    vi.mocked(api.get).mockResolvedValueOnce(user)
    vi.mocked(removeBrowserPushSubscription).mockResolvedValueOnce(
      "https://push.example.test/current-subscription",
    )
    vi.mocked(notificationApi.unsubscribePush).mockResolvedValueOnce(undefined)
    vi.mocked(api.post).mockResolvedValueOnce(undefined)

    renderAuth()
    await waitFor(() => expect(screen.getByTestId("authenticated").textContent).toBe("true"))
    fireEvent.click(screen.getByRole("button", { name: "Logout" }))

    await waitFor(() => expect(screen.getByTestId("authenticated").textContent).toBe("false"))
    expect(removeBrowserPushSubscription).toHaveBeenCalledOnce()
    expect(notificationApi.unsubscribePush).toHaveBeenCalledWith(
      "https://push.example.test/current-subscription",
    )
    expect(vi.mocked(notificationApi.unsubscribePush).mock.invocationCallOrder[0]).toBeLessThan(
      vi.mocked(api.post).mock.invocationCallOrder[0],
    )
  })

  it("retains authenticated state when backend logout fails", async () => {
    vi.mocked(api.get).mockResolvedValueOnce(user)
    vi.mocked(api.post).mockRejectedValueOnce(new ApiError("network failure", null, "network"))

    renderAuth()
    await waitFor(() => expect(screen.getByTestId("authenticated").textContent).toBe("true"))
    vi.mocked(clearCsrfToken).mockClear()
    fireEvent.click(screen.getByRole("button", { name: "Logout" }))

    await waitFor(() => expect(screen.getByTestId("operation").textContent).toBe("error"))
    expect(screen.getByTestId("authenticated").textContent).toBe("true")
    expect(clearCsrfToken).not.toHaveBeenCalled()
  })

  it("clears auth state after password change and preserves the forced-sign-in notice", async () => {
    vi.mocked(api.get).mockResolvedValueOnce(user)
    vi.mocked(api.post).mockResolvedValueOnce(undefined)

    renderAuth()
    await waitFor(() => expect(screen.getByTestId("authenticated").textContent).toBe("true"))
    vi.mocked(clearCsrfToken).mockClear()
    fireEvent.click(screen.getByRole("button", { name: "Change password" }))

    await waitFor(() => expect(screen.getByTestId("authenticated").textContent).toBe("false"))
    expect(api.post).toHaveBeenCalledWith("/api/auth/change-password", {
      currentPassword: "old-password",
      newPassword: "new-password",
    })
    expect(screen.getByTestId("notice").textContent).toBe(
      "Password changed successfully. Please sign in again.",
    )
    expect(clearCsrfToken).toHaveBeenCalledOnce()
  })

  it("clears auth state after account deletion using the typed email", async () => {
    vi.mocked(api.get).mockResolvedValueOnce(user)
    vi.mocked(api.post).mockResolvedValueOnce(undefined)

    renderAuth()
    await waitFor(() => expect(screen.getByTestId("authenticated").textContent).toBe("true"))
    vi.mocked(clearCsrfToken).mockClear()
    fireEvent.click(screen.getByRole("button", { name: "Delete account" }))

    await waitFor(() => expect(screen.getByTestId("authenticated").textContent).toBe("false"))
    expect(api.post).toHaveBeenCalledWith("/api/auth/delete-account", {
      password: "password",
      email: "user@example.com",
    })
    expect(screen.getByTestId("notice").textContent).toBe(
      "Your account has been permanently deleted.",
    )
    expect(clearCsrfToken).toHaveBeenCalledOnce()
  })
})

describe("how this browser last signed in", () => {
  // Generated per run: no credential-like literals in the source.
  const secret = `pw-${crypto.randomUUID()}`
  const googleOnly = { ...user, hasPassword: false, authProviders: ["GOOGLE"] }
  const both = { ...user, authProviders: ["PASSWORD", "GOOGLE"] }
  let auth: { current: ReturnType<typeof useAuth> }
  let session: typeof user | null

  /** Opens the app with {@link restored} as the session the server knows, if any. */
  async function open(restored: typeof user | null, path = "/") {
    session = restored
    window.history.replaceState({ ddScreen: "login" }, "", path)
    auth = renderHook(useAuth, { wrapper: AuthProvider }).result
    await waitFor(() => expect(auth.current.isLoading).toBe(false))
  }

  const run = (action: () => Promise<unknown>) => act(async () => void (await action()))
  const address = () => window.location.pathname + window.location.search + window.location.hash

  const registration = {
    displayName: user.displayName,
    email: user.email,
    password: secret,
    termsAccepted: true,
    privacyPolicyAcknowledged: true,
    bornIn: { month: 1, year: 1990 },
  } as const

  beforeEach(() => {
    vi.resetAllMocks()
    window.localStorage.clear()
    vi.mocked(currentAuthGeneration).mockReturnValue(0)
    vi.mocked(api.get).mockImplementation(async (path) => {
      if (path !== "/api/auth/me") return { google: true, passwordReset: false }
      if (!session) throw new ApiError("anonymous", 401, "unauthenticated")
      return session
    })
  })

  afterEach(() => {
    cleanup()
    forgetAgeRefusal()
    window.history.replaceState(null, "", "/")
  })

  it.each([
    ["login", "email", () => auth.current.login(user.email, secret)],
    ["register", "email", () => auth.current.register(registration)],
    [
      "recovery",
      "email",
      () =>
        auth.current.completeEmailVerificationRecovery({
          email: user.email,
          code: "",
          newPassword: secret,
        }),
    ],
    ["Google link", "google", () => auth.current.completeGoogleLink(secret)],
  ] as const)("remembers a successful %s as %s", async (_name, method, signIn) => {
    await open(null)
    expect(readLastSignIn()).toBeNull()
    vi.mocked(api.post).mockImplementationOnce(async () => (session = both))
    await run(signIn)
    expect(readLastSignIn()).toBe(method)
  })

  it("stores nothing for a failed login, or one that leaves no session", async () => {
    await open(null)
    vi.mocked(api.post).mockRejectedValueOnce(new ApiError("Wrong", 401, "unauthenticated"))
    await run(() => expect(auth.current.login(user.email, secret)).rejects.toThrow())
    await run(() => expect(auth.current.login(user.email, secret)).rejects.toThrow())
    expect(readLastSignIn()).toBeNull()
  })

  it("remembers coming back from Google once, and removes only its own parameter", async () => {
    rememberLastSignIn("email")
    await open(both, "/?requestId=r1&auth=google-success&x=2#part")
    expect(readLastSignIn()).toBe("google")
    expect(address()).toBe("/?requestId=r1&x=2#part")
    expect(window.history.state).toEqual({ ddScreen: "login" })
  })

  it("still remembers coming back from Google when the first session check needed a retry", async () => {
    rememberLastSignIn("email")
    vi.mocked(api.get).mockRejectedValueOnce(new ApiError("offline", null, "network"))
    await open(both, "/?auth=google-success&x=2")
    expect(readLastSignIn()).toBe("email")
    await run(() => auth.current.refreshUser())
    expect(readLastSignIn()).toBe("google")
    expect(address()).toBe("/?x=2")
  })

  it.each([
    ["no session", null, null],
    ["an account without Google", { ...user, hasPassword: false, authProviders: [] }, null],
  ])("doesn't take google-success at its word with %s", async (_name, restored, expected) => {
    await open(restored, "/?auth=google-success&x=2")
    expect(readLastSignIn()).toBe(expected)
    expect(address()).toBe("/?x=2")
  })

  it.each(["google-error", "google-link-required", "google-reauthenticated"])(
    "leaves %s to the screens that read it",
    async (result) => {
      rememberLastSignIn("email")
      await open(both, `/?auth=${result}`)
      expect(readLastSignIn()).toBe("email")
      expect(address()).toBe(`/?auth=${result}`)
    },
  )

  it.each([
    ["a password only", user, null, "email"],
    ["Google only", googleOnly, null, "google"],
    ["both", both, null, null],
    ["a remembered value", googleOnly, "email", "email"],
  ] as const)("already signed in with %s", async (_name, restored, before, after) => {
    if (before) rememberLastSignIn(before)
    await open({ ...restored, authProviders: [...restored.authProviders] })
    expect(readLastSignIn()).toBe(after)
  })

  it("is kept after signing out and a password change, and forgotten with the account", async () => {
    await open(user)
    await run(() => auth.current.logout())
    expect(readLastSignIn()).toBe("email")
    await run(() => auth.current.changePassword(secret, secret))
    expect(readLastSignIn()).toBe("email")
    await run(() => auth.current.deleteAccount(secret, user.email))
    expect(readLastSignIn()).toBeNull()
  })

  it.each([
    ["sign-up", () => auth.current.register(registration)],
    ["review", () => auth.current.completeLegalAcceptance({ month: 1, year: 2020 })],
  ])("is forgotten when the %s refuses a new account for age", async (_name, answer) => {
    await open(user)
    expect(readLastSignIn()).toBe("email")
    vi.mocked(api.post).mockRejectedValueOnce(
      new ApiError("Refused", 403, "forbidden", { error: "AGE_REQUIREMENT" }),
    )
    await run(() => expect(answer()).rejects.toThrow())
    expect(readLastSignIn()).toBeNull()
  })
})
