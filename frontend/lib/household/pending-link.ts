/**
 * A household link someone opened but hasn't joined with yet, for up to a week. Two copies:
 *
 * - sessionStorage, this tab's own: a refresh keeps the invite chosen here, whatever other tabs do.
 * - localStorage, shared: sign-up may finish in another tab, which has no copy of its own.
 *
 * `autoJoin` is set once the person chose "Create account to join" or "I already have an
 * account": as soon as they're fully signed in, the app joins for them. A link opened while
 * already signed in waits for them to tap Join.
 */

const STORAGE_KEY = "dirtyduty.pending-household-link"
const MAX_AGE_MS = 7 * 24 * 60 * 60 * 1000
const TOKEN_PATTERN = /^[A-Za-z0-9_-]{43}$/
/**
 * This tab is done with its invite. Kept in place of its own copy, so that a refresh doesn't fall
 * back to an invite another tab is still using.
 */
const FINISHED = "finished"
/**
 * Shared: the invites finished in this browser in the last week, and when. A tab that still has
 * its own copy of one (sign-up finished in another tab) must not join with it again later, perhaps
 * for somebody else who signs in there.
 */
const FINISHED_LINKS_KEY = "dirtyduty.finished-household-links"

export type PendingHouseholdLink = {
  token: string
  autoJoin: boolean
  savedAt: number
}

type FinishedLink = { token: string; at: number }

type Store = "sessionStorage" | "localStorage"

export function isLinkToken(value: string) {
  return TOKEN_PATTERN.test(value)
}

// Storage can be unavailable (private mode), and even naming it can throw: the link then still
// works on this page.

function readStore(store: Store, key = STORAGE_KEY) {
  try {
    return window[store].getItem(key)
  } catch {
    return null
  }
}

function removeFrom(store: Store, key = STORAGE_KEY) {
  try {
    window[store].removeItem(key)
  } catch {
    // Nothing to clear.
  }
}

function writeStore(store: Store, value: string, key = STORAGE_KEY) {
  try {
    window[store].setItem(key, value)
  } catch {
    // An older link left here would win over this one.
    removeFrom(store, key)
  }
}

function parseLink(raw: string, now: number): PendingHouseholdLink | null {
  try {
    const parsed = JSON.parse(raw) as Partial<PendingHouseholdLink>
    if (
      typeof parsed.token !== "string" ||
      !isLinkToken(parsed.token) ||
      typeof parsed.savedAt !== "number" ||
      now - parsed.savedAt > MAX_AGE_MS ||
      parsed.savedAt > now + 60_000
    ) {
      return null
    }
    return { token: parsed.token, autoJoin: parsed.autoJoin === true, savedAt: parsed.savedAt }
  } catch {
    return null
  }
}

function readLink(store: Store, now: number) {
  const raw = readStore(store)
  if (raw === null) return null
  const link = parseLink(raw, now)
  if (!link) removeFrom(store)
  return link
}

function finishedLinks(now: number): FinishedLink[] {
  try {
    const stored: unknown = JSON.parse(readStore("localStorage", FINISHED_LINKS_KEY) ?? "[]")
    return (Array.isArray(stored) ? (stored as (Partial<FinishedLink> | null)[]) : []).filter(
      (link): link is FinishedLink =>
        typeof link?.token === "string" &&
        typeof link.at === "number" &&
        now - link.at <= MAX_AGE_MS,
    )
  } catch {
    return []
  }
}

export function readPendingLink(now = Date.now()): PendingHouseholdLink | null {
  if (typeof window === "undefined" || readStore("sessionStorage") === FINISHED) return null
  const own = readLink("sessionStorage", now)
  if (!own) return readLink("localStorage", now)
  if (finishedLinks(now).some(({ token, at }) => token === own.token && at >= own.savedAt)) {
    writeStore("sessionStorage", FINISHED)
    return null
  }
  return own
}

export function savePendingLink(token: string, autoJoin: boolean, now = Date.now()) {
  if (typeof window === "undefined" || !isLinkToken(token)) return
  const link: PendingHouseholdLink = { token, autoJoin, savedAt: now }
  const value = JSON.stringify(link)
  writeStore("sessionStorage", value)
  writeStore("localStorage", value)
}

/**
 * Done with `token`, here and in any other tab that has it. The shared copy goes too, unless it's
 * another invite.
 */
export function finishPendingLink(token: string | undefined, now = Date.now()) {
  if (typeof window === "undefined") return
  writeStore("sessionStorage", FINISHED)
  if (!token) return
  if (readLink("localStorage", now)?.token === token) removeFrom("localStorage")
  const others = finishedLinks(now).filter((link) => link.token !== token)
  writeStore("localStorage", JSON.stringify([...others, { token, at: now }]), FINISHED_LINKS_KEY)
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
