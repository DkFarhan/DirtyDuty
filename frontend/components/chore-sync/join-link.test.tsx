// @vitest-environment jsdom

import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import "@/test/every-screen"
import { AppShell } from "./app-shell"
import { clearCsrfToken } from "../../lib/auth/api"
import { readPendingLink, savePendingLink } from "../../lib/household/pending-link"
import { stubAuthFeatures } from "../../test/stub-auth-features"

vi.mock("@/lib/board/api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@/lib/board/api")>()
  return {
    ...actual,
    boardApi: {
      ...actual.boardApi,
      board: () =>
        Promise.resolve({
          posts: [],
          pastCount: 0,
          unseenCount: 0,
          viewerIsAdmin: false,
          members: [],
        }),
      unseen: () => Promise.resolve({ unseenCount: 0 }),
    },
  }
})

const API = "http://localhost:8080/api"
/** The launch animation hides the app for its first second or so. */
const launch = { timeout: 4_000 }
const fetchMock = vi.fn<typeof fetch>()
const user = {
  userId: "user-1",
  displayName: "Sam",
  email: "sam@example.com",
  emailVerified: true,
  hasPassword: true,
  authProviders: ["PASSWORD"],
}
const household = {
  id: "home-1",
  name: "The Common Room",
  timezone: "UTC",
  currentUserRole: "MEMBER",
  createdAt: "2026-09-25T12:00:00Z",
}
const dashboard = {
  weekSummary: { completedCount: 0, totalCount: 0, completionPercentage: 0 },
  today: [],
  thisWeek: [],
}

function jsonResponse(payload: unknown, status = 200) {
  return new Response(JSON.stringify(payload), {
    status,
    headers: { "content-type": "application/json" },
  })
}

/** Shaped like a server token (43 base64url characters); generated, never a literal. */
function randomLinkToken() {
  const bytes = crypto.getRandomValues(new Uint8Array(32))
  return btoa(String.fromCharCode(...bytes))
    .replace(/\+/g, "-")
    .replace(/\//g, "_")
    .replace(/=+$/, "")
}

type Server = {
  signedIn: boolean
  memberOf: (typeof household)[]
  joinResult: { status: number; body: unknown }
  previewResult: { status: number; body: unknown }
}

function serve(server: Server) {
  fetchMock.mockImplementation(async (input, init) => {
    const url = String(input)
    const method = init?.method ?? "GET"
    if (url === `${API}/auth/me`) {
      return server.signedIn ? jsonResponse(user) : jsonResponse({}, 401)
    }
    if (url === `${API}/auth/csrf`) {
      return jsonResponse({ token: "link-csrf", headerName: "X-CSRF-TOKEN" })
    }
    if (url === `${API}/households` && method === "GET") return jsonResponse(server.memberOf)
    if (url === `${API}/household-links/preview`) {
      return jsonResponse(server.previewResult.body, server.previewResult.status)
    }
    if (url === `${API}/household-links/join`) {
      if (
        server.joinResult.status === 200 &&
        !server.memberOf.some(({ id }) => id === household.id)
      ) {
        server.memberOf = [...server.memberOf, household]
      }
      return jsonResponse(server.joinResult.body, server.joinResult.status)
    }
    if (url.endsWith("/dashboard")) return jsonResponse(dashboard)
    if (url.endsWith("/unread-count")) return jsonResponse({ count: 0 })
    if (url.endsWith("/requests")) return jsonResponse({ forMe: [], mine: [] })
    return undefined as unknown as Response
  })
}

function joinCalls() {
  return fetchMock.mock.calls.filter(([url]) => url === `${API}/household-links/join`)
}

describe("household link join", () => {
  let token: string
  let server: Server

  beforeEach(() => {
    fetchMock.mockReset()
    stubAuthFeatures(fetchMock)
    clearCsrfToken()
    localStorage.clear()
    sessionStorage.clear()
    token = randomLinkToken()
    server = {
      signedIn: false,
      memberOf: [],
      joinResult: { status: 200, body: { household, alreadyMember: false } },
      previewResult: {
        status: 200,
        body: { householdName: "The Common Room", activeMemberCount: 4 },
      },
    }
    serve(server)
  })

  afterEach(() => {
    cleanup()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
    clearCsrfToken()
  })

  it("previews the household signed out and keeps the pending join through sign-up", async () => {
    render(<AppShell initialScreen="join-link" joinToken={token} />)

    expect(await screen.findByRole("heading", { name: "The Common Room" }, launch)).toBeTruthy()
    // The shared brand header, without the tagline.
    expect(document.querySelectorAll("[data-brand-header]")).toHaveLength(1)
    expect(screen.queryByText("Keep your home running smoothly")).toBeNull()
    expect(screen.getByText("4 members")).toBeTruthy()
    expect(screen.getByText("You’ll join as a member")).toBeTruthy()
    expect(screen.getByText("You’ll join The Common Room right after you sign in.")).toBeTruthy()
    const preview = fetchMock.mock.calls.find(([url]) => url === `${API}/household-links/preview`)
    expect(preview?.[1]?.body).toBe(JSON.stringify({ token }))

    fireEvent.click(screen.getByRole("button", { name: "Create account to join" }))
    expect(await screen.findByRole("button", { name: /Create account/i })).toBeTruthy()
    expect(readPendingLink()).toMatchObject({ token, autoJoin: true })
    expect(joinCalls()).toHaveLength(0)

    // Sign-up, email verification or the Google redirect bring them back to "/" in a new page.
    cleanup()
    server.signedIn = true
    render(<AppShell />)

    expect(await screen.findByText("Welcome to The Common Room.", {}, launch)).toBeTruthy()
    expect(joinCalls()).toHaveLength(1)
    expect(joinCalls()[0][1]?.body).toBe(JSON.stringify({ token }))
    expect(readPendingLink()).toBeNull()
    expect(await screen.findByText("Yours today", {}, launch)).toBeTruthy()
  })

  it("asks a signed-in person to confirm before joining", async () => {
    server.signedIn = true
    render(<AppShell initialScreen="join-link" joinToken={token} />)

    const join = await screen.findByRole("button", { name: "Join The Common Room" }, launch)
    expect(document.querySelectorAll("[data-brand-header]")).toHaveLength(1)
    expect(screen.getByText(/Signed in as Sam\./)).toBeTruthy()
    expect(screen.getByRole("button", { name: "Switch account" })).toBeTruthy()
    expect(joinCalls()).toHaveLength(0)

    fireEvent.click(join)
    expect(await screen.findByText("Welcome to The Common Room.")).toBeTruthy()
    expect(joinCalls()).toHaveLength(1)
  })

  it("switches to the household they just joined when they already had another", async () => {
    server.signedIn = true
    server.memberOf = [{ ...household, id: "home-0", name: "Old Flat" }]
    render(<AppShell initialScreen="join-link" joinToken={token} />)

    fireEvent.click(await screen.findByRole("button", { name: "Join The Common Room" }, launch))
    expect(await screen.findByText("Welcome to The Common Room.", {}, launch)).toBeTruthy()
    await waitFor(() =>
      expect(
        fetchMock.mock.calls.some(([url]) => url === `${API}/households/home-1/dashboard`),
      ).toBe(true),
    )
  })

  it("takes someone already in the household home", async () => {
    server.signedIn = true
    server.memberOf = [household]
    server.joinResult = { status: 200, body: { household, alreadyMember: true } }
    render(<AppShell initialScreen="join-link" joinToken={token} />)

    fireEvent.click(await screen.findByRole("button", { name: "Join The Common Room" }, launch))
    expect(
      await screen.findByRole("heading", { name: "You’re already in The Common Room." }),
    ).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Go to Home" }))
    expect(await screen.findByText("Yours today", {}, launch)).toBeTruthy()
    expect(screen.queryByText("Welcome to The Common Room.")).toBeNull()
  })

  it("tells someone already in the household straight away, before any tap on Join", async () => {
    server.signedIn = true
    server.memberOf = [household]
    server.previewResult = {
      status: 200,
      body: {
        householdName: "The Common Room",
        activeMemberCount: 4,
        alreadyMember: true,
        householdId: household.id,
      },
    }
    render(<AppShell initialScreen="join-link" joinToken={token} />)

    expect(
      await screen.findByRole("heading", { name: "You’re already in The Common Room." }, launch),
    ).toBeTruthy()
    expect(screen.queryByRole("button", { name: "Join The Common Room" })).toBeNull()
    expect(joinCalls()).toHaveLength(0)
    fireEvent.click(screen.getByRole("button", { name: "Go to Home" }))
    expect(await screen.findByText("Yours today", {}, launch)).toBeTruthy()
  })

  it("doesn't join for someone who signs in to an invite they're already in", async () => {
    render(<AppShell initialScreen="join-link" joinToken={token} />)
    fireEvent.click(await screen.findByRole("button", { name: "Create account to join" }, launch))
    expect(readPendingLink()).toMatchObject({ token, autoJoin: true })

    // They had an account after all, and sign in to it: back on "/" in a new page.
    cleanup()
    server.signedIn = true
    server.memberOf = [household]
    server.previewResult = {
      status: 200,
      body: {
        householdName: "The Common Room",
        activeMemberCount: 4,
        alreadyMember: true,
        householdId: household.id,
      },
    }
    render(<AppShell />)

    expect(
      await screen.findByRole("heading", { name: "You’re already in The Common Room." }, launch),
    ).toBeTruthy()
    expect(joinCalls()).toHaveLength(0)
  })

  it("refreshes the household list before taking an existing member home", async () => {
    const oldFlat = { ...household, id: "home-0", name: "Old Flat" }
    server.signedIn = true
    server.memberOf = [oldFlat]
    server.previewResult = {
      status: 200,
      body: {
        householdName: "The Common Room",
        activeMemberCount: 4,
        alreadyMember: true,
        householdId: household.id,
      },
    }
    render(<AppShell initialScreen="join-link" joinToken={token} />)
    const goHome = await screen.findByRole("button", { name: "Go to Home" }, launch)

    // The list loaded at sign-in didn't have it yet (they were added since).
    server.memberOf = [oldFlat, household]
    fireEvent.click(goHome)

    await waitFor(
      () =>
        expect(
          fetchMock.mock.calls.some(([url]) => url === `${API}/households/home-1/dashboard`),
        ).toBe(true),
      launch,
    )
    expect(fetchMock.mock.calls.some(([url]) => url === `${API}/households/home-0/dashboard`)).toBe(
      false,
    )
  })

  it("names the household on Create account and goes back to the invite", async () => {
    render(<AppShell initialScreen="join-link" joinToken={token} />)
    fireEvent.click(await screen.findByRole("button", { name: "Create account to join" }, launch))

    expect(await screen.findByText("Create an account to join The Common Room.")).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Back to invite" }))
    expect(await screen.findByRole("heading", { name: "The Common Room" })).toBeTruthy()
  })

  it("leaves /join/<token> and its tab title once joined", async () => {
    server.signedIn = true
    window.history.replaceState(null, "", `/join/${token}`)
    document.title = "Join a household | DirtyDuty"
    render(<AppShell initialScreen="join-link" joinToken={token} />)

    fireEvent.click(await screen.findByRole("button", { name: "Join The Common Room" }, launch))
    expect(await screen.findByText("Welcome to The Common Room.")).toBeTruthy()
    expect(window.location.pathname).toBe("/")
    expect(document.title).not.toContain("Join a household")
    window.history.replaceState(null, "", "/")
  })

  it("says a reset or unknown link doesn't work and points back to a housemate", async () => {
    server.previewResult = { status: 404, body: { message: "This invite link doesn't work." } }
    render(<AppShell initialScreen="join-link" joinToken={token} />)

    expect(
      await screen.findByRole("heading", { name: /^This invite isn’t valid\sanymore\.$/ }, launch),
    ).toBeTruthy()
    expect(screen.queryByText(/invite code/i)).toBeNull()
    expect(screen.getByRole("button", { name: "Go to DirtyDuty" })).toBeTruthy()
  })

  it("says a cut-off link doesn't work, and doesn't open an older invite instead", async () => {
    savePendingLink(randomLinkToken(), true)
    render(<AppShell initialScreen="join-link" joinToken={token.slice(0, 20)} />)

    expect(await screen.findByText("This invite isn’t valid anymore.", {}, launch)).toBeTruthy()
    expect(fetchMock.mock.calls.some(([url]) => String(url).includes("household-links"))).toBe(
      false,
    )
  })

  it("opens the link flow when a link is pasted on Join household", async () => {
    server.signedIn = true
    render(<AppShell initialScreen="join-household" />)

    const field = await screen.findByLabelText("Invite link", {}, launch)
    fireEvent.change(field, {
      target: { value: `  ${window.location.origin}/join/${token} ` },
    })
    fireEvent.click(await screen.findByRole("button", { name: "Join household" }, launch))

    expect(await screen.findByRole("button", { name: "Join The Common Room" })).toBeTruthy()
    await waitFor(() =>
      expect(fetchMock.mock.calls.some(([url]) => url === `${API}/households/join`)).toBe(false),
    )
  })

  it("shows an inline error when what's pasted on Join household isn't an invite link", async () => {
    server.signedIn = true
    render(<AppShell initialScreen="join-household" />)

    const field = await screen.findByLabelText("Invite link", {}, launch)
    fireEvent.change(field, { target: { value: "abCd12" } })
    fireEvent.click(await screen.findByRole("button", { name: "Join household" }, launch))

    expect((await screen.findByRole("alert")).textContent).toBe(
      "That doesn’t look like an invite link. Ask a housemate to send you the link.",
    )
    expect(field.getAttribute("aria-invalid")).toBe("true")
    expect(fetchMock.mock.calls.some(([url]) => String(url).includes("/household-links/"))).toBe(
      false,
    )
  })
})
