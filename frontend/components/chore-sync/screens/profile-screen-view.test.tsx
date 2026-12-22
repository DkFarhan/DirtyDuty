// @vitest-environment jsdom

import { readFileSync } from "node:fs"
import { cleanup, fireEvent, render, screen } from "@testing-library/react"
import { afterEach, describe, expect, it, vi } from "vitest"
import type { Profile } from "@/lib/profile/api"
import { ProfileScreenView } from "./profile-screen-view"
import styles from "./profile-screen-view.module.css"

const profile: Profile = {
  id: "profile-1",
  displayName: "Riley Chen",
  email: "riley@example.test",
  avatarUrl: null,
  householdName: "Cedar House",
  assigned: 4,
  completed: 3,
  completionRate: 75,
}

describe("ProfileScreenView", () => {
  afterEach(cleanup)

  it("shows the Insights row only to an Insights admin", () => {
    const onNavigate = vi.fn()
    const view = (showInsights?: boolean) => (
      <ProfileScreenView
        error=""
        initials="R"
        isSubmitting={false}
        notificationError=""
        onEdit={vi.fn()}
        onNavigate={onNavigate}
        onNotifications={vi.fn()}
        onPrimaryNavigate={vi.fn()}
        onRetryNotifications={vi.fn()}
        onRetryProfile={vi.fn()}
        onSignOut={vi.fn()}
        profile={profile}
        showInsights={showInsights}
        theme="light"
        unreadCount={0}
      />
    )
    const { rerender } = render(view())
    expect(screen.queryByRole("button", { name: /Insights/ })).toBeNull()
    rerender(view(false))
    expect(screen.queryByRole("button", { name: /Insights/ })).toBeNull()

    rerender(view(true))
    fireEvent.click(screen.getByRole("button", { name: /Insights/ }))
    expect(onNavigate).toHaveBeenCalledWith("insights")
  })

  it("renders account details and preserves the profile destinations and primary navigation", () => {
    const onEdit = vi.fn()
    const onNotifications = vi.fn()
    const onNavigate = vi.fn()
    const onPrimaryNavigate = vi.fn()

    render(
      <ProfileScreenView
        error=""
        initials="R"
        isSubmitting={false}
        notificationError=""
        onEdit={onEdit}
        onNavigate={onNavigate}
        onNotifications={onNotifications}
        onPrimaryNavigate={onPrimaryNavigate}
        onRetryNotifications={vi.fn()}
        onRetryProfile={vi.fn()}
        onSignOut={vi.fn()}
        profile={profile}
        theme="dark"
        unreadCount={2}
      />,
    )

    // The unread count uses Home's badge colours (accent, not coral).
    expect(screen.getByLabelText("2 unread").className).toContain(styles.unreadBadge)
    const css = readFileSync("components/chore-sync/screens/profile-screen-view.module.css", "utf8")
    expect(css).toMatch(/\n\.unreadBadge \{[^}]*color: #061923;[^}]*background: #76e9de;/)
    expect(css).toMatch(
      /\.light \.unreadBadge \{[^}]*color: #edf8f4;[^}]*background: var\(--ui-accent\);/,
    )
    expect(screen.getByText("Riley Chen")).toBeTruthy()
    expect(screen.getByText("riley@example.test")).toBeTruthy()
    expect(screen.getByText("Cedar House")).toBeTruthy()
    // F15: no "Coming soon" rewards card (Progress ships points, medals and quests).
    expect(screen.queryByText("Rewards & streaks")).toBeNull()
    expect(
      document.querySelector('img[src="/profile-redesign/icons/identity-rim-dark.svg"]'),
    ).toBeTruthy()
    expect(screen.getByRole("navigation", { name: "Primary navigation" })).toBeTruthy()
    expect(document.querySelector("[data-profile-redesign]")?.className).toContain("dark")

    fireEvent.click(screen.getByRole("button", { name: "Edit profile" }))
    fireEvent.click(screen.getByRole("button", { name: /Notifications/ }))
    fireEvent.click(screen.getByRole("button", { name: /Privacy & security/ }))
    fireEvent.click(screen.getByRole("button", { name: /Appearance/ }))
    fireEvent.click(screen.getByRole("button", { name: /Help & support/ }))
    fireEvent.click(screen.getByRole("button", { name: "Home" }))

    expect(onEdit).toHaveBeenCalledOnce()
    expect(onNotifications).toHaveBeenCalledOnce()
    expect(onNavigate).toHaveBeenNthCalledWith(1, "privacy-security")
    expect(onNavigate).toHaveBeenNthCalledWith(2, "appearance")
    expect(onNavigate).toHaveBeenNthCalledWith(3, "help-support")
    expect(onPrimaryNavigate).toHaveBeenCalledWith("dashboard")
  })

  it("keeps retry and sign-out controls available for their controller actions", () => {
    const onRetryProfile = vi.fn()
    const onRetryNotifications = vi.fn()
    const onSignOut = vi.fn()
    render(
      <ProfileScreenView
        error="Profile request failed"
        initials="R"
        isSubmitting={false}
        notificationError="Notification count failed"
        onEdit={vi.fn()}
        onNavigate={vi.fn()}
        onNotifications={vi.fn()}
        onPrimaryNavigate={vi.fn()}
        onRetryNotifications={onRetryNotifications}
        onRetryProfile={onRetryProfile}
        onSignOut={onSignOut}
        profile={null}
        theme="light"
        unreadCount={0}
      />,
    )

    fireEvent.click(screen.getByRole("button", { name: "Try again" }))
    fireEvent.click(screen.getByRole("button", { name: "Retry" }))
    fireEvent.click(screen.getByRole("button", { name: "Sign out" }))

    expect(onRetryProfile).toHaveBeenCalledOnce()
    expect(onRetryNotifications).toHaveBeenCalledOnce()
    expect(onSignOut).toHaveBeenCalledOnce()
  })
  it("shows the Away mode row off, and on in violet with its end date", () => {
    const onAway = vi.fn()
    const props = {
      error: "",
      initials: "R",
      isSubmitting: false,
      notificationError: "",
      onEdit: vi.fn(),
      onNavigate: vi.fn(),
      onNotifications: vi.fn(),
      onPrimaryNavigate: vi.fn(),
      onRetryNotifications: vi.fn(),
      onRetryProfile: vi.fn(),
      onSignOut: vi.fn(),
      profile,
      theme: "light" as const,
      unreadCount: 0,
      onAway,
    }
    const { rerender } = render(<ProfileScreenView {...props} awayValue="Off" />)
    const row = screen.getByRole("button", { name: /Away mode/ })
    expect(row.textContent).toContain("Off")
    expect(row.getAttribute("data-away")).toBe("off")
    fireEvent.click(row)
    expect(onAway).toHaveBeenCalledTimes(1)

    rerender(<ProfileScreenView {...props} awayOn awayValue="Until Sun, Nov 30" />)
    const on = screen.getByRole("button", { name: /Away mode/ })
    expect(on.textContent).toContain("Until Sun, Nov 30")
    expect(on.getAttribute("data-away")).toBe("on")

    // Without a household there's no row.
    rerender(<ProfileScreenView {...props} awayValue={null} />)
    expect(screen.queryByRole("button", { name: /Away mode/ })).toBeNull()
  })
})
