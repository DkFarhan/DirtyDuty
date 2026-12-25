/**
 * Whether a sign-up in this browser session was refused because of age, so it can't simply be tried
 * again with another answer. Only that it happened is kept, never the month or year; closing the
 * tab ends it.
 */
const STORAGE_KEY = "dirtyduty.sign-up-refused"

let refused = false

export function rememberAgeRefusal() {
  refused = true
  try {
    window.sessionStorage.setItem(STORAGE_KEY, "1")
  } catch {
    // Storage can be unavailable (private mode): kept in memory until a reload.
  }
}

export function wasAgeRefused() {
  if (refused) return true
  if (typeof window === "undefined") return false
  try {
    return window.sessionStorage.getItem(STORAGE_KEY) !== null
  } catch {
    return false
  }
}

/** For tests. */
export function forgetAgeRefusal() {
  refused = false
  window.sessionStorage.removeItem(STORAGE_KEY)
}
