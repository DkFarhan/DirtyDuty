import { describe, expect, it } from "vitest"
import { getAuthRedirect } from "./routing"
import { getHouseholdRedirect, mayOpen } from "../household/routing"

describe("auth route protection", () => {
  it("does not redirect while /me restoration is loading", () => {
    expect(getAuthRedirect("dashboard", false, true)).toBeNull()
  })

  describe("household-aware routing", () => {
    it("routes empty accounts into onboarding and existing accounts to dashboard", () => {
      expect(getHouseholdRedirect("login", true, "empty", 0)).toBe("welcome")
      expect(getHouseholdRedirect("dashboard", true, "empty", 0)).toBe("welcome")
      expect(getHouseholdRedirect("login", true, "has-households", 1)).toBe("dashboard")
      expect(getHouseholdRedirect("welcome", true, "has-households", 1)).toBe("dashboard")
      expect(getHouseholdRedirect("appearance", true, "has-households", 1)).toBeNull()
    })

    it("does not convert household loading or failure into an empty state", () => {
      expect(getHouseholdRedirect("dashboard", true, "loading", 0)).toBeNull()
      expect(getHouseholdRedirect("welcome", true, "error", 0)).toBeNull()
    })

    it("permits onboarding only when there are no households", () => {
      expect(getHouseholdRedirect("create-household", true, "empty", 0)).toBeNull()
      expect(getHouseholdRedirect("join-household", true, "empty", 0)).toBeNull()
      expect(getHouseholdRedirect("create-household", true, "has-households", 2)).toBe("dashboard")
      expect(getHouseholdRedirect("join-household", true, "has-households", 2)).toBe("dashboard")
    })

    it("allows account privacy settings without a household", () => {
      expect(getHouseholdRedirect("privacy-security", true, "empty", 0)).toBeNull()
    })
  })

  it("redirects unauthenticated users away from protected screens", () => {
    expect(getAuthRedirect("dashboard", false, false)).toBe("login")
    expect(getAuthRedirect("profile", false, false)).toBe("login")
    expect(getAuthRedirect("appearance", false, false)).toBe("login")
  })

  it("sends a signed-out person on any app screen to sign in, not just a listed few", () => {
    // Back after signing out can land on any of these.
    for (const screen of [
      "notifications",
      "progress",
      "trophy-case",
      "edit-profile",
      "verify-email",
    ] as const) {
      expect(getAuthRedirect(screen, false, false)).toBe("login")
    }
    for (const screen of [
      "login",
      "register",
      "forgot-password",
      "reset-password",
      "join-link",
    ] as const) {
      expect(getAuthRedirect(screen, false, false)).toBeNull()
    }
  })

  it("redirects authenticated users away from login and registration", () => {
    expect(getAuthRedirect("login", true, false)).toBe("welcome")
    expect(getAuthRedirect("register", true, false)).toBe("welcome")
  })

  it("requires unverified authenticated users to verify before accessing app screens", () => {
    expect(getAuthRedirect("dashboard", true, false, false)).toBe("verify-email")
    expect(getAuthRedirect("legal-acceptance", true, false, false)).toBe("verify-email")
    expect(getAuthRedirect("login", true, false, false)).toBe("verify-email")
    expect(getAuthRedirect("verify-email", true, false, false)).toBeNull()
    expect(getAuthRedirect("verify-email", true, false, true)).toBe("welcome")
    expect(getAuthRedirect("verify-email", false, false, false)).toBe("login")
  })

  it("requires personalization only for newly onboarded verified accounts", () => {
    expect(getAuthRedirect("welcome", true, false, true, true)).toBe("display-name-personalization")
    expect(getAuthRedirect("login", true, false, true, true)).toBe("display-name-personalization")
    expect(getAuthRedirect("dashboard", true, false, true, true)).toBe(
      "display-name-personalization",
    )
    expect(getAuthRedirect("privacy-security", true, false, true, true)).toBeNull()
    expect(getAuthRedirect("legal-acceptance", true, false, true, true)).toBeNull()
    expect(getAuthRedirect("welcome", true, false, false, true)).toBe("verify-email")
    expect(getAuthRedirect("display-name-personalization", true, false, true, false)).toBe(
      "welcome",
    )
    expect(getAuthRedirect("welcome", true, false, true, false)).toBeNull()
  })

  it("leaves public login and authenticated protected screens unchanged", () => {
    expect(getAuthRedirect("login", false, false)).toBeNull()
    expect(getAuthRedirect("dashboard", true, false)).toBeNull()
  })

  it("keeps Manage chores for owners and admins, once the role is known", () => {
    expect(mayOpen("admin", "OWNER")).toBe(true)
    expect(mayOpen("admin", "ADMIN")).toBe(true)
    expect(mayOpen("admin", undefined)).toBe(true)
    expect(mayOpen("admin", "MEMBER")).toBe(false)
    expect(mayOpen("household", "MEMBER")).toBe(true)
  })
})
