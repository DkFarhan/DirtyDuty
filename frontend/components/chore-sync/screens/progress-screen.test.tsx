// @vitest-environment jsdom

import { act, cleanup, render, screen } from "@testing-library/react"
import { afterEach, describe, expect, it, vi } from "vitest"
import { createProgressPreviewFixture } from "@/components/progress/progress-preview-fixtures"
import { ChoreSyncProvider } from "@/lib/chore-sync/store"
import { progressApi } from "@/lib/progress/api"
import { StaticProgressProvider } from "@/lib/progress/progress-context"
import { ProgressScreen } from "./progress-screen"

afterEach(cleanup)

describe("ProgressScreen", () => {
  it("never shows the previous household's standings after a household switch", async () => {
    const { me, household } = createProgressPreviewFixture("five")
    vi.mocked(progressApi.household).mockResolvedValueOnce(household!)
    const tree = (householdId: string) => (
      <ChoreSyncProvider initialScreen="progress">
        <StaticProgressProvider value={{ me, householdId, householdName: "Home" }}>
          <ProgressScreen theme="dark" />
        </StaticProgressProvider>
      </ChoreSyncProvider>
    )
    const { rerender } = render(tree("house-1"))
    expect(await screen.findByText("Sam")).toBeTruthy()

    // The other household's standings haven't arrived yet.
    vi.mocked(progressApi.household).mockImplementation(() => new Promise(() => {}))
    await act(async () => rerender(tree("house-2")))

    expect(screen.queryByText("Sam")).toBeNull()
    expect(screen.queryByText("Rubayet")).toBeNull()
    expect(screen.getByRole("status", { name: "Loading progress" })).toBeTruthy()
  })
})
