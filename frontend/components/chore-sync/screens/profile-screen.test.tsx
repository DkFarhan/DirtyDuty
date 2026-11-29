// @vitest-environment jsdom

import { cleanup, fireEvent, render, screen } from "@testing-library/react"
import { useEffect } from "react"
import { afterEach, describe, expect, it, vi } from "vitest"
import { ChoreSyncProvider, useChoreSync } from "@/lib/chore-sync/store"
import type { ProgressMe } from "@/lib/progress/api"
import { StaticProgressProvider } from "@/lib/progress/progress-context"
import { ProfileScreen } from "./profile-screen"

vi.mock("@/lib/auth/auth-context", () => ({ useAuth: () => ({ logout: vi.fn() }) }))
vi.mock("@/lib/household/household-context", () => ({
  useHouseholds: () => ({ activeHousehold: null }),
}))
vi.mock("@/lib/data-sync/data-sync-context", async (importOriginal) => ({
  ...(await importOriginal<typeof import("@/lib/data-sync/data-sync-context")>()),
  useDataSync: () => ({ revision: 0, invalidate: vi.fn() }),
}))
vi.mock("@/lib/profile/api", () => ({
  profileApi: {
    get: vi.fn(async () => ({
      id: "p1",
      displayName: "Alex",
      email: "alex@example.test",
      avatarUrl: null,
      householdName: "The Common Room",
      assigned: 0,
      completed: 0,
      completionRate: 0,
    })),
  },
}))
vi.mock("@/lib/notifications/api", () => ({
  notificationApi: { unreadCount: vi.fn(async () => ({ count: 0 })) },
}))

afterEach(cleanup)

/** Visits Board (a main tab), then opens Profile, as the avatar ring would. */
function FromBoardToProfile() {
  const { screen: current, navigate } = useChoreSync()
  useEffect(() => {
    navigate("board")
    navigate("profile")
  }, [navigate])
  return current === "profile" ? <ProfileScreen theme="dark" /> : <p>On {current}</p>
}

describe("Profile behind the avatar ring", () => {
  it("shows Back instead of the bottom nav, and Back returns to the last main tab", async () => {
    render(
      <ChoreSyncProvider initialScreen="dashboard">
        <StaticProgressProvider value={{ me: {} as ProgressMe }}>
          <FromBoardToProfile />
        </StaticProgressProvider>
      </ChoreSyncProvider>,
    )

    const back = await screen.findByRole("button", { name: "Back" })
    expect(screen.queryByRole("navigation", { name: "Primary navigation" })).toBeNull()

    fireEvent.click(back)
    expect(screen.getByText("On board")).toBeTruthy()
  })

  it("keeps the bottom nav and no Back while Progress is off", async () => {
    render(
      <ChoreSyncProvider initialScreen="profile">
        <ProfileScreen theme="dark" />
      </ChoreSyncProvider>,
    )
    expect(await screen.findByRole("navigation", { name: "Primary navigation" })).toBeTruthy()
    expect(screen.queryByRole("button", { name: "Back" })).toBeNull()
  })
})
