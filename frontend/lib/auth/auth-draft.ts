/**
 * What someone has typed on a signed-out screen (names and email addresses, never passwords),
 * kept in memory only: it survives moving between screens and Back and Forward in the app, and a
 * reload clears it (the browser's autofill offers it again). Never in web storage, where it would
 * sit in clear text.
 */
export type AuthDraftKey = "register" | "login" | "forgot-password"

const drafts = new Map<AuthDraftKey, Record<string, string>>()
let handedOffEmail: string | null = null

export function readAuthDraft<T extends Record<string, string>>(key: AuthDraftKey): Partial<T> {
  return { ...drafts.get(key) } as Partial<T>
}

export function saveAuthDraft(key: AuthDraftKey, draft: Record<string, string>) {
  drafts.set(key, { ...draft })
}

export function clearAuthDraft(key: AuthDraftKey) {
  drafts.delete(key)
}

/** An email Register passes to Sign in or Forgot password ("already registered" actions). */
export function handOffEmail(email: string) {
  handedOffEmail = email
}

export function readHandedOffEmail() {
  return handedOffEmail
}

export function clearHandedOffEmail() {
  handedOffEmail = null
}

/** Forgets everything (tests, and anything else that needs a clean slate). */
export function clearAllAuthDrafts() {
  drafts.clear()
  handedOffEmail = null
}
