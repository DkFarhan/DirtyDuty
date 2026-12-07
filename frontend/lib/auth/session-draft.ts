/**
 * What someone has typed on a signed-out screen (names and email addresses, never passwords),
 * kept for the browser tab so a reload doesn't wipe it.
 */
export type AuthDraftKey = "register" | "login" | "forgot-password"

const storageKey = (key: AuthDraftKey) => `auth-draft-${key}`

export function readAuthDraft<T extends Record<string, string>>(key: AuthDraftKey): Partial<T> {
  if (typeof window === "undefined") return {}
  try {
    const value: unknown = JSON.parse(window.sessionStorage.getItem(storageKey(key)) ?? "{}")
    if (!value || typeof value !== "object") return {}
    return Object.fromEntries(
      Object.entries(value).filter(
        (entry): entry is [string, string] => typeof entry[1] === "string",
      ),
    ) as Partial<T>
  } catch {
    return {}
  }
}

export function saveAuthDraft(key: AuthDraftKey, draft: Record<string, string>) {
  if (typeof window === "undefined") return
  try {
    window.sessionStorage.setItem(storageKey(key), JSON.stringify(draft))
  } catch {
    // Storage full or blocked: the draft just isn't kept.
  }
}

export function clearAuthDraft(key: AuthDraftKey) {
  if (typeof window === "undefined") return
  try {
    window.sessionStorage.removeItem(storageKey(key))
  } catch {
    // Nothing to clear.
  }
}
