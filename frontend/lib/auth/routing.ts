import type { Screen } from "../chore-sync/types"

/**
 * The screens a signed-out person may be on. Every other screen needs a session, so a signed-out
 * person who reaches one (Back after signing out, an old history entry) goes to sign-in.
 */
const publicScreens = new Set<Screen>([
  "login",
  "register",
  "forgot-password",
  "reset-password",
  "join-link",
])

export function getAuthRedirect(
  screen: Screen,
  isAuthenticated: boolean,
  isLoading: boolean,
  emailVerified = true,
  displayNamePersonalizationPending = false,
): Screen | null {
  if (isLoading) return null
  if (!isAuthenticated && !publicScreens.has(screen)) return "login"
  if (isAuthenticated && !emailVerified && screen !== "verify-email") return "verify-email"
  if (isAuthenticated && emailVerified && screen === "verify-email") return "welcome"
  if (
    isAuthenticated &&
    emailVerified &&
    displayNamePersonalizationPending &&
    screen !== "display-name-personalization" &&
    screen !== "legal-acceptance" &&
    screen !== "privacy-security" &&
    screen !== "forgot-password" &&
    screen !== "reset-password"
  ) {
    return "display-name-personalization"
  }
  if (
    isAuthenticated &&
    emailVerified &&
    !displayNamePersonalizationPending &&
    screen === "display-name-personalization"
  ) {
    return "welcome"
  }
  if (isAuthenticated && (screen === "login" || screen === "register")) return "welcome"
  return null
}
