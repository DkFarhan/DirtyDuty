/**
 * How this browser last signed in, for the "Last used" badge on the sign-in screen. Only the
 * method is kept, never who signed in or when. It outlives signing out.
 */
const STORAGE_KEY = "dirtyduty.last-sign-in"

export type SignInMethod = "email" | "google"

export function readLastSignIn(): SignInMethod | null {
  try {
    const value = window.localStorage.getItem(STORAGE_KEY)
    return value === "email" || value === "google" ? value : null
  } catch {
    return null
  }
}

export function rememberLastSignIn(method: SignInMethod) {
  try {
    window.localStorage.setItem(STORAGE_KEY, method)
  } catch {
    // Storage can be unavailable (private mode): the badge just isn't shown.
  }
}

export function forgetLastSignIn() {
  try {
    window.localStorage.removeItem(STORAGE_KEY)
  } catch {
    // Nothing could be stored either.
  }
}
