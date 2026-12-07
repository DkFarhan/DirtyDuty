/** The tab title outside the routes that set their own (/join/<token>, /reset-password, …). */
export const DEFAULT_TITLE = "DirtyDuty — Keep your home running smoothly"

/**
 * Leaves a route like /reset-password or /join/<token> for "/" without a page load, keeping the
 * current screen on the history entry, and puts the default tab title back (the route's own
 * title would otherwise stay).
 */
export function leaveRouteForHome() {
  if (typeof window === "undefined" || window.location.pathname === "/") return
  const ddScreen = (window.history.state as { ddScreen?: unknown } | null)?.ddScreen
  window.history.replaceState(ddScreen ? { ddScreen } : {}, "", "/")
  document.title = DEFAULT_TITLE
}
