import { apiUrl } from "@/lib/auth/api"

/**
 * First-party usage beacons (C2): a random id in this browser's storage (no cookie), sent to our
 * own server only. Fire-and-forget: never awaited by the UI, never throws. Anonymous beacons are
 * skipped when the browser asks not to be tracked (Global Privacy Control or Do Not Track).
 */

const ANON_ID_KEY = "dd.analytics.anonId"
const VISIT_DAY_KEY = "dd.analytics.visitDay"
const LINKED_KEY = "dd.analytics.linkedAnonId"

let authStartSent = false

function storage(): Storage | null {
  try {
    return typeof window === "undefined" ? null : window.localStorage
  } catch {
    return null
  }
}

/** The browser asked not to be tracked. */
export function trackingDeclined(): boolean {
  try {
    if (typeof navigator === "undefined") return true
    const nav = navigator as Navigator & { globalPrivacyControl?: boolean; msDoNotTrack?: string }
    const win = window as Window & { doNotTrack?: string }
    return (
      nav.globalPrivacyControl === true ||
      nav.doNotTrack === "1" ||
      nav.doNotTrack === "yes" ||
      nav.msDoNotTrack === "1" ||
      win.doNotTrack === "1"
    )
  } catch {
    return true
  }
}

function randomId(): string | null {
  try {
    if (typeof crypto !== "undefined" && typeof crypto.randomUUID === "function") {
      return crypto.randomUUID()
    }
  } catch {
    // fall through
  }
  return null
}

const UUID_PATTERN = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/

/** This browser's anonymous id; created on the first beacon when {@code create} is set. */
function anonId(create: boolean): string | null {
  const store = storage()
  if (!store) return null
  const existing = store.getItem(ANON_ID_KEY)
  if (existing && UUID_PATTERN.test(existing)) return existing
  if (!create) return null
  const id = randomId()
  if (!id) return null
  store.setItem(ANON_ID_KEY, id)
  return id
}

function device(): "mobile" | "desktop" {
  try {
    const coarse = window.matchMedia?.("(pointer: coarse)").matches ?? false
    return coarse || /Mobi|Android|iPhone|iPad/i.test(navigator.userAgent) ? "mobile" : "desktop"
  } catch {
    return "desktop"
  }
}

function standalone(): boolean {
  try {
    const nav = navigator as Navigator & { standalone?: boolean }
    return (
      window.matchMedia?.("(display-mode: standalone)").matches === true || nav.standalone === true
    )
  } catch {
    return false
  }
}

function send(body: Record<string, unknown>) {
  try {
    void fetch(apiUrl("/api/events"), {
      method: "POST",
      keepalive: true,
      credentials: "include",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    }).catch(() => undefined)
  } catch {
    // Never surfaces: analytics must not affect the app.
  }
}

function utcDay(now: Date) {
  return now.toISOString().slice(0, 10)
}

/** A signed-out visit to the app's launch: at most once per browser per UTC day. */
export function trackVisit(now: Date = new Date()) {
  try {
    if (trackingDeclined()) return
    const store = storage()
    if (!store) return
    const today = utcDay(now)
    if (store.getItem(VISIT_DAY_KEY) === today) return
    const id = anonId(true)
    if (!id) return
    store.setItem(VISIT_DAY_KEY, today)
    send({ name: "visit", anonId: id, device: device(), standalone: standalone() })
  } catch {
    // ignore
  }
}

/** Someone started signing up or in (opened sign-up, or engaged the sign-in form). */
export function trackAuthStart() {
  try {
    if (authStartSent || trackingDeclined()) return
    const id = anonId(true)
    if (!id) return
    authStartSent = true
    send({ name: "auth_start", anonId: id, device: device(), standalone: standalone() })
  } catch {
    // ignore
  }
}

/**
 * After sign-in or sign-up: tells the server this browser's earlier anonymous steps were this
 * person's, once per anonymous id. Nothing to link if this browser never sent a beacon.
 */
export function linkUser() {
  try {
    if (trackingDeclined()) return
    const store = storage()
    const id = anonId(false)
    if (!store || !id || store.getItem(LINKED_KEY) === id) return
    store.setItem(LINKED_KEY, id)
    send({ name: "link_user", anonId: id })
  } catch {
    // ignore
  }
}

/** Tests only. */
export function resetAnalyticsForTests() {
  authStartSent = false
}
