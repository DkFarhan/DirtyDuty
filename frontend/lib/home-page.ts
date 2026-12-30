/**
 * Who sees what at "/": visitors get the landing page, everyone else the app. Decided on the
 * server (proxy.ts), before any HTML is sent, so somebody signed in only sees the landing page when
 * they follow a link into it: "/?see", from the other public pages' footer.
 */
export type HomePage = {
  page: "landing" | "app"
  /** The backend's Set-Cookie headers, for the browser. */
  setCookies: string[]
}

const SESSION_COOKIE = "SESSION="
const TIMEOUT_MS = 1000

/** Server only, read when it runs: in production the backend's address inside the network. */
function internalApiUrl() {
  const url =
    process.env.INTERNAL_API_URL || process.env.NEXT_PUBLIC_API_BASE_URL || "http://localhost:8080"
  return url.replace(/\/$/, "")
}

/** The query says the app was meant: a phone alert, the return from Google, the installed app. */
function asksForTheApp(query: URLSearchParams) {
  return query.has("auth") || query.has("screen") || query.get("source") === "app"
}

export async function homePageFor(
  query: URLSearchParams,
  cookieHeader: string | null,
): Promise<HomePage> {
  if (asksForTheApp(query)) return { page: "app", setCookies: [] }
  if (query.has("see")) return { page: "landing", setCookies: [] }

  // As the browser sent it, and no other cookie.
  const session = (cookieHeader ?? "")
    .split(";")
    .map((cookie) => cookie.trim())
    .filter((cookie) => cookie.startsWith(SESSION_COOKIE))
    .join("; ")
  if (!session) return { page: "landing", setCookies: [] }

  // The cookie alone doesn't mean signed in: opening the sign-in page starts a session too. Not
  // /api/auth/me: that counts as using the app, and this may be a prefetch nobody opens.
  try {
    const response = await fetch(`${internalApiUrl()}/api/auth/session`, {
      headers: { Cookie: session },
      cache: "no-store",
      redirect: "manual",
      signal: AbortSignal.timeout(TIMEOUT_MS),
    })
    void response.body?.cancel().catch(() => undefined)
    return {
      page: response.status === 401 ? "landing" : "app",
      setCookies: response.headers.getSetCookie(),
    }
  } catch {
    // Slow or down: the app handles that, and somebody signed in must not get the landing page.
    return { page: "app", setCookies: [] }
  }
}
