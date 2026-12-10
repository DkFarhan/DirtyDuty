/**
 * A household link someone opened but hasn't joined with yet. It lives in localStorage so it
 * survives sign-up, sign-in, the Google redirect and email verification (which may finish in
 * another tab), and it expires after a week.
 *
 * `autoJoin` is set once the person chose "Create account to join" or "I already have an
 * account": as soon as they're fully signed in, the app joins for them. A link opened while
 * already signed in waits for them to tap Join.
 */

const STORAGE_KEY = "dirtyduty.pending-household-link"
const MAX_AGE_MS = 7 * 24 * 60 * 60 * 1000
const TOKEN_PATTERN = /^[A-Za-z0-9_-]{43}$/

export type PendingHouseholdLink = {
  token: string
  autoJoin: boolean
  savedAt: number
}

export function isLinkToken(value: string) {
  return TOKEN_PATTERN.test(value)
}

export function readPendingLink(now = Date.now()): PendingHouseholdLink | null {
  if (typeof window === "undefined") return null
  try {
    const raw = window.localStorage.getItem(STORAGE_KEY)
    if (!raw) return null
    const parsed = JSON.parse(raw) as Partial<PendingHouseholdLink>
    if (
      typeof parsed.token !== "string" ||
      !isLinkToken(parsed.token) ||
      typeof parsed.savedAt !== "number" ||
      now - parsed.savedAt > MAX_AGE_MS ||
      parsed.savedAt > now + 60_000
    ) {
      window.localStorage.removeItem(STORAGE_KEY)
      return null
    }
    return { token: parsed.token, autoJoin: parsed.autoJoin === true, savedAt: parsed.savedAt }
  } catch {
    return null
  }
}

export function savePendingLink(token: string, autoJoin: boolean, now = Date.now()) {
  if (typeof window === "undefined" || !isLinkToken(token)) return
  try {
    const value: PendingHouseholdLink = { token, autoJoin, savedAt: now }
    window.localStorage.setItem(STORAGE_KEY, JSON.stringify(value))
  } catch {
    // Storage can be unavailable (private mode); the link still works on this page.
  }
}

export function clearPendingLink() {
  if (typeof window === "undefined") return
  try {
    window.localStorage.removeItem(STORAGE_KEY)
  } catch {
    // Nothing to clear.
  }
}

export type JoinInput = { kind: "link"; token: string } | { kind: "invalid" }

const INVALID: JoinInput = { kind: "invalid" }

/**
 * What someone pasted on Join household. Only an invite link is accepted: our own
 * `https://<host>/join/<token>` (the scheme may be left off), or the bare token. Anything else,
 * including a link to another site, is invalid. Empty input is null.
 */
export function parseJoinInput(input: string, ourHost = currentHost()): JoinInput | null {
  const value = input.trim()
  if (!value) return null
  if (isLinkToken(value)) return { kind: "link", token: value }
  let url: URL
  try {
    url = new URL(/^[a-z][a-z0-9+.-]*:\/\//i.test(value) ? value : `https://${value}`)
  } catch {
    return INVALID
  }
  if (url.protocol !== "https:" && url.protocol !== "http:") return INVALID
  if (ourHost && url.host.toLowerCase() !== ourHost.toLowerCase()) return INVALID
  const match = /^\/join\/([A-Za-z0-9_-]+)\/?$/.exec(url.pathname)
  if (!match || !isLinkToken(match[1])) return INVALID
  return { kind: "link", token: match[1] }
}

function currentHost() {
  return typeof window === "undefined" ? "" : window.location.host
}
