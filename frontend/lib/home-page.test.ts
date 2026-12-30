import { randomUUID } from "node:crypto"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { NextRequest } from "next/server"
import { LANDING_ROUTE } from "@/components/landing/v8/content"
import { proxy } from "@/proxy"

const BACKEND = "http://backend.test:8080"
const session = `SESSION=${randomUUID()}`
const backend = vi.fn<typeof fetch>()

/** Opens an address and says which page the server picked. */
async function open(path: string, cookie?: string) {
  const response = await proxy(
    new NextRequest(`http://localhost${path}`, { headers: cookie ? { cookie } : {} }),
  )
  const rewrite = response.headers.get("x-middleware-rewrite")
  return {
    response,
    page: rewrite && new URL(rewrite).pathname === LANDING_ROUTE ? "landing" : "app",
  }
}

describe('what "/" shows', () => {
  beforeEach(() => {
    vi.stubGlobal("fetch", backend)
    vi.stubEnv("INTERNAL_API_URL", BACKEND)
  })
  afterEach(() => {
    vi.unstubAllGlobals()
    vi.unstubAllEnvs()
    backend.mockReset()
  })

  it.each(["/", "/?utm_source=poster&ref=friend"])(
    "is the landing page without a session, and the backend isn't asked (%s)",
    async (path) => {
      const { page, response } = await open(path, "theme=dark")
      expect(page).toBe("landing")
      expect(response.headers.get("Cache-Control")).toBe("private, no-store")
      expect(response.headers.get("Content-Security-Policy-Report-Only")).toContain("'nonce-")
      expect(backend).not.toHaveBeenCalled()
    },
  )

  it.each(["/?screen=my-chores", "/?auth=google-error", "/?source=app"])(
    "is the app for %s, signed in or not",
    async (path) => {
      expect((await open(path)).page).toBe("app")
      expect((await open(path, session)).page).toBe("app")
      expect(backend).not.toHaveBeenCalled()
    },
  )

  it("is the landing page for a link into it, signed in or not", async () => {
    expect((await open("/?see")).page).toBe("landing")
    expect((await open("/?see", session)).page).toBe("landing")
    expect((await open("/?see&screen=board", session)).page).toBe("app")
    expect(backend).not.toHaveBeenCalled()
  })

  it.each([
    [204, "app"],
    [401, "landing"],
    // A backend without this endpoint yet: signed in, and signed in with an unverified email.
    [404, "app"],
    [403, "app"],
    [500, "app"],
  ])("follows the backend's answer to a session: %i is the %s", async (status, expected) => {
    backend.mockResolvedValue(new Response(null, { status }))
    const { page, response } = await open("/?utm_source=poster", `theme=dark; ${session}; other=1`)

    expect(page).toBe(expected)
    expect(response.headers.get("Cache-Control")).toBe("private, no-store")
    expect(backend).toHaveBeenCalledExactlyOnceWith(
      `${BACKEND}/api/auth/session`,
      expect.objectContaining({ headers: { Cookie: session } }),
    )
  })

  it("is the app when the backend takes longer than a second", async () => {
    backend.mockImplementation(
      (_url, init) =>
        new Promise((_, reject) => {
          init?.signal?.addEventListener("abort", () => reject(init.signal?.reason))
        }),
    )
    const before = Date.now()
    expect((await open("/", session)).page).toBe("app")
    expect(Date.now() - before).toBeLessThan(2000)
  })

  it("passes a renewed cookie on to the browser", async () => {
    const renewed = `${session}; Path=/; HttpOnly`
    backend.mockResolvedValue(
      new Response(null, { status: 204, headers: { "Set-Cookie": renewed } }),
    )
    expect((await open("/", session)).response.headers.getSetCookie()).toEqual([renewed])
  })

  it("leaves every other page alone, and the landing page has no address of its own", async () => {
    for (const path of ["/login", "/join", "/join/abc"]) {
      expect((await open(path, session)).page).toBe("app")
    }
    const { response } = await open(LANDING_ROUTE)
    expect(response.status).toBe(307)
    expect(new URL(response.headers.get("Location")!, "http://localhost").pathname).toBe("/")
    expect(backend).not.toHaveBeenCalled()
  })
})
