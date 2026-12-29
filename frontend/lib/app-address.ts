import { DEFAULT_TITLE, SIGN_IN_TITLE, SIGN_UP_TITLE } from "@/lib/app-title"
import type { Screen } from "@/lib/chore-sync/types"

/** The addresses app/(app)/page.tsx serves, and the request header that tells it which one. */
export const APP_PAGES = new Set(["/", "/login", "/join"])
export const APP_PAGE_HEADER = "x-app-page"

/** Pages that belong to signed-out screens: any other screen shown there moves on to "/". */
const signedOutPages = new Set(["/login", "/join", "/reset-password"])

/** The query to keep: a tapped alert's target. How the app was opened is done with. */
function keptQuery(search: string) {
  const query = new URLSearchParams(search)
  query.delete("source")
  const kept = query.toString()
  return kept && `?${kept}`
}

/**
 * The address {@link screen} belongs at, or undefined to leave it. App screens have none of their
 * own: they are all at "/", which shows the landing page to anyone signed out, so sign-in is at
 * /login and sign-up at /join. An invite (/join/<token>) keeps its address until it's done with.
 */
export function addressFor(
  screen: Screen,
  { pathname, search }: { pathname: string; search: string } = window.location,
): string | undefined {
  const at = (path: string) =>
    pathname === path
      ? undefined
      : path + (pathname === "/" || signedOutPages.has(pathname) ? keptQuery(search) : "")

  switch (screen) {
    case "login":
      return at("/login")
    case "register":
      return pathname.startsWith("/join/") ? undefined : at("/join")
    case "forgot-password":
      return pathname === "/reset-password" ? at("/login") : undefined
    case "reset-password":
    case "join-link":
      return undefined
    default:
      return signedOutPages.has(pathname) ? at("/") : undefined
  }
}

/**
 * Puts the tab title right after the app moved between its own addresses (the title from before
 * would stay). Every other page keeps the one it came with.
 */
export function syncTitle() {
  const { pathname } = window.location
  if (APP_PAGES.has(pathname)) {
    document.title =
      pathname === "/login" ? SIGN_IN_TITLE : pathname === "/join" ? SIGN_UP_TITLE : DEFAULT_TITLE
  }
}
