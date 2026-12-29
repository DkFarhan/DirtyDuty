// @vitest-environment jsdom
import { act, cleanup, fireEvent, render, screen } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import "@/test/every-screen"
import { AppShell } from "./app-shell"
import { REMOVAL_LOOKUP_TIMEOUT_MS } from "./screens/welcome-screen"
import { clearCsrfToken } from "@/lib/auth/api"
import { stubAuthFeatures } from "../../test/stub-auth-features"

const fetchMock = vi.fn<typeof fetch>()
const user = {
  userId: "ben",
  displayName: "Ben",
  email: "ben@example.test",
  emailVerified: true,
  hasPassword: true,
  authProviders: ["PASSWORD"],
}

function json(payload: unknown, status = 200) {
  return new Response(JSON.stringify(payload), {
    status,
    headers: { "content-type": "application/json" },
  })
}

function start(removal?: { householdName: string | null } | "never") {
  stubAuthFeatures(fetchMock, undefined, { removal })
  fetchMock.mockImplementation(async (input) => {
    const url = String(input)
    if (url.endsWith("/api/auth/me")) return json(user)
    if (url.endsWith("/api/households")) return json([])
    return json({}, 404)
  })
  render(<AppShell />)
}

describe("a member removed from their household (F67)", () => {
  beforeEach(() => {
    fetchMock.mockReset()
    clearCsrfToken()
    localStorage.clear()
    sessionStorage.clear()
  })

  afterEach(() => {
    cleanup()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it("says which household and offers joining with a link or creating one", async () => {
    start({ householdName: "Maple Street" })

    expect(
      await screen.findByRole("heading", { name: "You were removed from Maple Street" }),
    ).toBeTruthy()
    expect(
      screen.getByText("You can join another household with an invite link or start your own."),
    ).toBeTruthy()
    expect(screen.queryByText("Welcome!")).toBeNull()

    fireEvent.click(screen.getByRole("button", { name: /Join with a link/ }))
    expect(await screen.findByRole("heading", { name: /join/i })).toBeTruthy()
  })

  it("offers Create a household through the usual flow", async () => {
    start({ householdName: "Maple Street" })
    await screen.findByRole("heading", { name: "You were removed from Maple Street" })

    fireEvent.click(screen.getByRole("button", { name: /Create a household/ }))
    expect(await screen.findByRole("heading", { name: /create/i })).toBeTruthy()
  })

  it("falls back to 'the household' when the name can't be shown", async () => {
    start({ householdName: null })
    expect(
      await screen.findByRole("heading", { name: "You were removed from the household" }),
    ).toBeTruthy()
  })

  it("shows the usual welcome to someone who wasn't removed", async () => {
    start()
    expect(await screen.findByRole("heading", { name: "Welcome!" })).toBeTruthy()
  })

  it("still offers Join and Create when the removal lookup never answers", async () => {
    start("never")
    // Signed in with no household: the welcome is waiting on the lookup.
    await screen.findByRole("banner")
    await act(async () => {
      await new Promise((resolve) => setTimeout(resolve, REMOVAL_LOOKUP_TIMEOUT_MS + 50))
    })
    expect(await screen.findByRole("heading", { name: "Welcome!" })).toBeTruthy()
    expect(screen.getByRole("button", { name: /Create a household/ })).toBeTruthy()
    expect(screen.getByRole("button", { name: /Join with a link/ })).toBeTruthy()
  }, 10_000)
})
