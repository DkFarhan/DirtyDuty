// @vitest-environment jsdom

import { act, cleanup, fireEvent, render, screen } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { holdUnsavedForm } from "@/lib/unsaved-text"
import { lazyScreen } from "./lazy-screen"
import { ScreenSlot } from "./screen-slot"

const app = vi.hoisted(() => ({
  user: { userId: "maya" } as { userId: string } | null,
  value: { screen: "dashboard", redirect: vi.fn(), reloadHere: vi.fn(() => true) },
}))

vi.mock("@/lib/auth/auth-context", () => ({
  AUTH_OFFLINE_ERROR: "Check your connection and try again.",
  useAuth: () => ({ user: app.user }),
}))
vi.mock("@/lib/household/household-context", () => ({
  useHouseholds: () => ({ activeHousehold: { id: "home" } }),
}))
vi.mock("@/lib/chore-sync/store", () => ({
  ChoreSyncScope: ({ children }: { children: React.ReactNode }) => children,
  useChoreSync: () => app.value,
}))

/** A screen whose file arrives, or fails, when the test says so. */
function fileOf(text: string) {
  const asked: Array<{ arrive: () => void; fail: () => void }> = []
  const Screen = lazyScreen(
    () =>
      new Promise<() => React.ReactElement>((resolve, reject) => {
        asked.push({
          arrive: () => resolve(() => <h1>{text}</h1>),
          fail: () => reject(new Error("gone")),
        })
      }),
  )
  return { Screen, asked }
}

const Home = () => <h1>Home</h1>
const wait = (ms = 1) => act(() => vi.advanceTimersByTimeAsync(ms))

/** Home, then {@link next}, whose file is on its way. */
async function openFromHome(next: React.ReactElement) {
  const view = render(
    <ScreenSlot>
      <Home />
    </ScreenSlot>,
  )
  view.rerender(<ScreenSlot>{next}</ScreenSlot>)
  await wait()
  return view
}

describe("the screen slot", () => {
  const answer = vi.fn(() => Promise.resolve({ ok: true }))

  beforeEach(() => {
    vi.useFakeTimers()
    vi.stubGlobal("fetch", answer)
    app.user = { userId: "maya" }
    app.value.reloadHere.mockClear().mockReturnValue(true)
    answer.mockClear().mockResolvedValue({ ok: true })
  })

  afterEach(() => {
    cleanup()
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  it("keeps the screen before it, out of reach, until the file is there", async () => {
    const { Screen, asked } = fileOf("Board")
    await openFromHome(<Screen />)

    expect(screen.getByText("Home").closest("[inert]")).toBeTruthy()
    expect(screen.queryByText("Loading…")).toBeNull()
    await wait(1000)
    expect(screen.getByRole("status").textContent).toBe("Loading…")

    asked[0].arrive()
    await wait()
    expect(screen.getByText("Board").closest("[inert]")).toBeNull()
    expect(screen.queryByText("Home")).toBeNull()
    expect(screen.queryByRole("status")).toBeNull()
  })

  it("shows the start's screen once its file is there, with nothing else drawing it again", async () => {
    const { Screen, asked } = fileOf("Board")
    render(
      <ScreenSlot>
        <Screen />
      </ScreenSlot>,
    )
    await wait()
    expect(screen.getByText("Loading…")).toBeTruthy()
    asked[0].arrive()
    await wait()
    expect(screen.getByText("Board")).toBeTruthy()
    expect(screen.queryByText("Loading…")).toBeNull()
  })

  it("shows a loaded screen at once", async () => {
    const { Screen, asked } = fileOf("Board")
    const loading = Screen.load()
    asked[0].arrive()
    await loading
    const view = render(
      <ScreenSlot>
        <Home />
      </ScreenSlot>,
    )
    view.rerender(
      <ScreenSlot>
        <Screen />
      </ScreenSlot>,
    )
    expect(screen.getByText("Board")).toBeTruthy()
  })

  it("doesn't keep someone's screen after they sign out", async () => {
    const { Screen } = fileOf("Sign in")
    const view = render(
      <ScreenSlot>
        <Home />
      </ScreenSlot>,
    )
    app.user = null
    view.rerender(
      <ScreenSlot>
        <Screen />
      </ScreenSlot>,
    )
    await wait()
    expect(screen.queryByText("Home")).toBeNull()
  })

  it("reloads for a file that is gone while the server answers", async () => {
    const { Screen, asked } = fileOf("Board")
    await openFromHome(<Screen />)
    asked[0].fail()
    await wait()
    expect(app.value.reloadHere).toHaveBeenCalledTimes(1)
    expect(screen.queryByRole("alert")).toBeNull()
  })

  it("shows a Reload button when the reload didn't help", async () => {
    app.value.reloadHere.mockReturnValue(false)
    const { Screen, asked } = fileOf("Board")
    await openFromHome(<Screen />)
    asked[0].fail()
    await wait()
    expect(screen.getByRole("alert").textContent).toContain("DirtyDuty was updated")
    expect(screen.getByRole("button", { name: "Reload" })).toBeTruthy()
    expect(screen.getByText("Home")).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Go back" }))
    expect(app.value.redirect).toHaveBeenCalledWith("dashboard")
    fireEvent.click(screen.getByRole("button", { name: "Reload" }))
    expect(app.value.reloadHere).toHaveBeenLastCalledWith(true)
  })

  it("never reloads by itself while something typed isn't saved", async () => {
    const release = holdUnsavedForm()
    const { Screen, asked } = fileOf("Board")
    await openFromHome(<Screen />)
    asked[0].fail()
    await wait()
    release()
    expect(app.value.reloadHere).not.toHaveBeenCalled()
    expect(screen.getByRole("button", { name: "Reload" })).toBeTruthy()
  })

  it("says so when offline, and tries again", async () => {
    answer.mockRejectedValue(new TypeError("offline"))
    const { Screen, asked } = fileOf("Board")
    await openFromHome(<Screen />)
    asked[0].fail()
    await wait()
    expect(screen.getByRole("alert").textContent).toContain("Can’t reach DirtyDuty")
    expect(app.value.reloadHere).not.toHaveBeenCalled()

    fireEvent.click(screen.getByRole("button", { name: "Try again" }))
    await wait()
    asked[1].arrive()
    await wait()
    expect(screen.getByText("Board")).toBeTruthy()
    expect(screen.queryByRole("alert")).toBeNull()
  })
})
