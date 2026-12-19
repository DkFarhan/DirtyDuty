import { vi } from "vitest"

/**
 * Answers the endpoints every signed-in screen asks for on its own, so tests that queue responses
 * in order aren't thrown off by them: the auth providers, and the removed-member check (F67; 204,
 * "not removed", unless {@link options}.removal says whose household it was, or is "never" for a
 * lookup that never answers).
 */
export function stubAuthFeatures(
  fetchMock: typeof fetch,
  features = { google: false, passwordReset: false, emailVerification: false },
  options: { removal?: { householdName: string | null } | "never" } = {},
) {
  vi.stubGlobal("fetch", (input: RequestInfo | URL, init?: RequestInit) => {
    if (String(input).endsWith("/api/auth/providers")) {
      return Promise.resolve(
        new Response(JSON.stringify(features), {
          status: 200,
          headers: { "content-type": "application/json" },
        }),
      )
    }
    if (String(input).endsWith("/api/households/removal")) {
      if (options.removal === "never") return new Promise<Response>(() => {})
      return Promise.resolve(
        options.removal
          ? new Response(JSON.stringify(options.removal), {
              status: 200,
              headers: { "content-type": "application/json" },
            })
          : new Response(null, { status: 204 }),
      )
    }
    return fetchMock(input, init)
  })
}
