/**
 * The phone alert someone tapped, until it can be marked as read. Only its id, and only for this
 * tab: signing in with Google leaves the page and loads it again, which would lose it otherwise.
 */
const KEY = "dd-tapped-alert"
/** For when storage fails: then it only survives until the page is loaded again. */
let inMemory: string | null = null
/** Handed over already: a stored id that couldn't be removed isn't handed over again. */
let taken = false

export function rememberTappedAlert(notificationId: string) {
  inMemory = notificationId
  taken = false
  try {
    sessionStorage.setItem(KEY, notificationId)
  } catch {
    // Storage is off or full: the id in memory is used, and it wins over an older stored one.
  }
}

/** The tapped alert's notification, once: it is forgotten as it's handed over. */
export function takeTappedAlert(): string | null {
  const remembered = inMemory
  inMemory = null
  if (taken) return null
  taken = true
  let stored: string | null = null
  try {
    stored = sessionStorage.getItem(KEY)
    sessionStorage.removeItem(KEY)
  } catch {
    // Storage is off, or failed partway.
  }
  // The one in memory is the latest tap; a stored one can be from an earlier one.
  return remembered ?? stored
}
