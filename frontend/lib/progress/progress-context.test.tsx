// @vitest-environment jsdom

import { act, cleanup, render, screen } from "@testing-library/react"
import { afterEach, describe, expect, it, vi } from "vitest"
import { ChoreSyncProvider } from "@/lib/chore-sync/store"
import { createProgressPreviewFixture } from "@/components/progress/progress-preview-fixtures"
import { progressApi, type ProgressMe } from "./api"
import { ProgressProvider, useProgress } from "./progress-context"

const session = vi.hoisted(() => ({ user: { userId: "user-a", displayName: "Ana" } }))
vi.mock("@/lib/auth/auth-context", () => ({ useAuth: () => ({ user: session.user }) }))
vi.mock("@/lib/household/household-context", () => ({
  useHouseholds: () => ({
    activeHousehold: { id: "house-1", name: "Home", timezone: "UTC" },
  }),
}))
vi.mock("@/lib/household/api", () => ({ householdApi: { members: vi.fn(async () => []) } }))

afterEach(cleanup)

function Probe() {
  const { status, me } = useProgress()
  return <p>{`${status}:${me ? me.totalPoints : "none"}`}</p>
}

describe("ProgressProvider", () => {
  it("clears the previous user's data at once when the user changes", async () => {
    const anas: ProgressMe = { ...createProgressPreviewFixture("five").me!, totalPoints: 4321 }
    // Every /me for this user answers (the provider also refetches when a main tab opens).
    vi.mocked(progressApi.me).mockResolvedValue(anas)
    // A fresh element each time, so React re-renders and the providers read the new user.
    const tree = () => (
      <ChoreSyncProvider initialScreen="dashboard">
        <ProgressProvider>
          <Probe />
        </ProgressProvider>
      </ChoreSyncProvider>
    )
    const { rerender } = render(tree())
    expect(await screen.findByText("enabled:4321")).toBeTruthy()

    // Another account signs in on this device; its /me hasn't answered yet.
    vi.mocked(progressApi.me).mockImplementation(() => new Promise(() => {}))
    session.user = { userId: "user-b", displayName: "Ben" }
    await act(async () => rerender(tree()))

    expect(screen.getByText("loading:none")).toBeTruthy()
    expect(screen.queryByText(/4321/)).toBeNull()
  })
})
