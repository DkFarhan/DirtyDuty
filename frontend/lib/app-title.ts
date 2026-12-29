/** The tab title outside the routes that set their own (/join/<token>, /reset-password, …). */
export const DEFAULT_TITLE = "DirtyDuty — Keep your home running smoothly"
export const SIGN_UP_TITLE = "Create your DirtyDuty account"
export const SIGN_IN_TITLE = "Sign in | DirtyDuty"

/**
 * Leaves a route like /reset-password or /join/<token> for "/" without a page load, keeping the
 * current screen on the history entry, and puts the default tab title back (the route's own
 * title would otherwise stay).
 */
export function leaveRouteForHome() {
  if (typeof window === "undefined" || window.location.pathname === "/") return
  window.history.replaceState(window.history.state, "", "/")
  document.title = DEFAULT_TITLE
}
