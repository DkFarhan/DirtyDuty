/**
 * The phone alert someone tapped, until it can be marked as read. Only its id, and only for this
 * tab: signing in with Google leaves the page and loads it again, which would lose it otherwise.
 */
const KEY = "dd-tapped-alert"
/** For when storage is off: then it only survives until the page is loaded again. */
let inMemory: string | null = null

export function rememberTappedAlert(notificationId: string) {
  inMemory = notificationId
  try {
    sessionStorage.setItem(KEY, notificationId)
  } catch {
    // Storage is off.
  }
}

/** The tapped alert's notification, once: it is forgotten as it's handed over. */
export function takeTappedAlert(): string | null {
  const remembered = inMemory
  inMemory = null
  try {
    const notificationId = sessionStorage.getItem(KEY) ?? remembered
    sessionStorage.removeItem(KEY)
    return notificationId
  } catch {
    return remembered
  }
}
