// @vitest-environment jsdom

import { act, cleanup, render, screen } from "@testing-library/react"
import { afterEach, describe, expect, it, vi } from "vitest"
import { ChoreSyncProvider, useChoreSync } from "@/lib/chore-sync/store"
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

  it("asks for /me once at start, and opening a tab doesn't make its data load twice", async () => {
    const mine: ProgressMe = createProgressPreviewFixture("five").me!
    vi.mocked(progressApi.me)
      .mockReset()
      .mockImplementation(async () => ({ ...mine }))
    session.user = { userId: "user-c", displayName: "Cas" }
    function Revision() {
      const { dataRevision, refresh } = useProgress()
      const { navigate } = useChoreSync()
      return (
        <>
          <p>{`revision:${dataRevision}`}</p>
          <button onClick={() => navigate("dashboard")}>home</button>
          <button onClick={() => navigate("progress")}>open</button>
          <button onClick={refresh}>refresh</button>
        </>
      )
    }
    render(
      <ChoreSyncProvider initialScreen="login">
        <ProgressProvider>
          <Revision />
        </ProgressProvider>
      </ChoreSyncProvider>,
    )
    // As the app starts: Home follows the start screen while /me is still on its way.
    screen.getByText("home").click()
    expect(await screen.findByText("revision:1")).toBeTruthy()
    expect(progressApi.me).toHaveBeenCalledTimes(1)

    await act(async () => screen.getByText("open").click())
    expect(progressApi.me).toHaveBeenCalledTimes(2)
    expect(screen.getByText("revision:1")).toBeTruthy()

    // A completion, a focus or refresh() does reload what is on screen.
    await act(async () => screen.getByText("refresh").click())
    expect(progressApi.me).toHaveBeenCalledTimes(3)
    expect(screen.getByText("revision:2")).toBeTruthy()

    // The week turned while a tab was opening: what it loaded was for the old one.
    mine.thisWeek = { ...mine.thisWeek, weekStart: "2099-01-05" }
    await act(async () => screen.getByText("home").click())
    expect(screen.getByText("revision:3")).toBeTruthy()
  })
})
