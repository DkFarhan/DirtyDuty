import type { Screen } from "@/lib/chore-sync/types"
import type { Household } from "./api"
import type { HouseholdStatus } from "./household-context"

/** Manage chores is for owners and admins; anyone else who opens its address goes Home. */
export function mayOpen(screen: Screen, role: Household["currentUserRole"] | undefined) {
  return screen !== "admin" || role === undefined || role === "OWNER" || role === "ADMIN"
}

const onboardingScreens = new Set<Screen>(["welcome", "create-household", "join-household"])
const authenticatedScreens = new Set<Screen>([
  "welcome",
  "create-household",
  "join-household",
  "dashboard",
  "my-chores",
  "calendar",
  "board",
  "board-post",
  "board-post-form",
  "board-past",
  "away-mode",
  "activity",
  "chore-history",
  "household",
  "admin",
  "create-chore",
  "profile",
  "household-settings",
  "notifications",
  "notification-preferences",
  "edit-profile",
  "appearance",
  "privacy-security",
  "help-support",
  "insights",
])

export function getHouseholdRedirect(
  screen: Screen,
  isAuthenticated: boolean,
  status: HouseholdStatus,
  householdsCount: number,
): Screen | null {
  if (!isAuthenticated || status === "loading" || status === "error") return null
  if (screen === "login" || screen === "register") {
    return householdsCount > 0 ? "dashboard" : "welcome"
  }
  if (!authenticatedScreens.has(screen)) return null
  if (householdsCount > 0 && onboardingScreens.has(screen)) return "dashboard"
  if (householdsCount === 0 && !onboardingScreens.has(screen) && screen !== "privacy-security") {
    return "welcome"
  }
  return null
}
