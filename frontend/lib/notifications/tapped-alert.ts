/**
 * The phone alert someone tapped, until it can be marked as read. Only its id, and only for this
 * tab: signing in with Google leaves the page and loads it again, which would lose it otherwise.
 */
const KEY = "dd-tapped-alert"

export function rememberTappedAlert(notificationId: string) {
  try {
    sessionStorage.setItem(KEY, notificationId)
  } catch {
    // Storage is off: the notification stays new until Notifications is opened.
  }
}

/** The tapped alert's notification, once: it is forgotten as it's handed over. */
export function takeTappedAlert(): string | null {
  try {
    const notificationId = sessionStorage.getItem(KEY)
    sessionStorage.removeItem(KEY)
    return notificationId
  } catch {
    return null
  }
}
