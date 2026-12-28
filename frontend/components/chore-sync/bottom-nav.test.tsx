// @vitest-environment jsdom

import { cleanup, fireEvent, render, screen } from "@testing-library/react"
import { afterEach, describe, expect, it, vi } from "vitest"
import type { ProgressMe } from "@/lib/progress/api"
import { StaticProgressProvider } from "@/lib/progress/progress-context"
import { BoardUnseenContext, BottomNav, type NavKey } from "./bottom-nav"
import styles from "./bottom-nav.module.css"

afterEach(cleanup)

describe("BottomNav", () => {
  it("uses the same redesigned icon geometry across destinations and explicit themes", () => {
    let referenceGeometry: string[] | undefined

    for (const theme of ["light", "dark"] as const) {
      for (const active of [
        "dashboard",
        "my-chores",
        "board",
        "household",
        "profile",
      ] as NavKey[]) {
        const { container, unmount } = render(
          <BottomNav
            active={active}
            ariaLabel="Preview navigation"
            navigate={vi.fn()}
            theme={theme}
          />,
        )
        const navigation = screen.getByRole("navigation", { name: "Preview navigation" })
        expect(navigation.getAttribute("data-theme")).toBe(theme)
        expect(
          navigation.querySelector(`.${styles.activeIsland}`)?.getAttribute("data-active"),
        ).toBe(active)
        expect(screen.getAllByRole("button")).toHaveLength(5)
        expect(
          screen
            .getByRole("button", {
              name:
                active === "dashboard"
                  ? "Home"
                  : active === "my-chores"
                    ? "My Chores"
                    : active === "board"
                      ? "Board"
                      : active === "household"
                        ? "Household"
                        : "Profile",
            })
            .getAttribute("aria-current"),
        ).toBe("page")

        const geometry = [...container.querySelectorAll("svg")].map((icon) =>
          [...icon.querySelectorAll("path")].map((path) => path.getAttribute("d")).join("|"),
        )
        referenceGeometry ??= geometry
        expect(geometry).toEqual(referenceGeometry)
        for (const path of container.querySelectorAll("path")) {
          expect(path.getAttribute("stroke")).toBe("currentColor")
          expect(path.getAttribute("stroke-width")).toBe("1.75")
        }
        unmount()
      }
    }
  })

  it("keeps the last place empty until it knows whether that is Progress or Profile", () => {
    const names = () => screen.getAllByRole("button").map((tab) => tab.textContent)
    const nav = (status: "loading" | "enabled" | "disabled", active: NavKey = "dashboard") => (
      <StaticProgressProvider value={{ status }}>
        <BottomNav active={active} navigate={vi.fn()} />
      </StaticProgressProvider>
    )
    const main = ["Home", "My Chores", "Board", "Household"]
    const { rerender } = render(nav("loading"))
    expect(names()).toEqual(main)
    rerender(nav("enabled"))
    expect(names()).toEqual([...main, "Progress"])
    rerender(nav("disabled"))
    expect(names()).toEqual([...main, "Profile"])
    // On the tab itself it is known.
    rerender(nav("loading", "progress"))
    expect(names()).toEqual([...main, "Progress"])
  })

  it("preserves navigation callback mapping and the primary navigation name by default", () => {
    const navigate = vi.fn()
    render(<BottomNav active="dashboard" navigate={navigate} />)

    expect(screen.getByRole("navigation", { name: "Primary navigation" })).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "My Chores" }))
    expect(navigate).toHaveBeenCalledWith("my-chores")
    expect(screen.getByRole("button", { name: "Home" }).getAttribute("aria-current")).toBe("page")
    fireEvent.click(screen.getByRole("button", { name: "Board" }))
    expect(navigate).toHaveBeenCalledWith("board")
  })

  it("marks the Board tab when there are unseen posts", () => {
    render(
      <BoardUnseenContext.Provider value={true}>
        <BottomNav active="dashboard" navigate={vi.fn()} />
      </BoardUnseenContext.Provider>,
    )
    expect(screen.getByRole("button", { name: "Board, new posts" })).toBeTruthy()
  })

  it("shows Progress as the 5th tab when Progress is on, and Profile when it is off", () => {
    const navigate = vi.fn()
    const { unmount } = render(
      <StaticProgressProvider value={{ me: {} as ProgressMe }}>
        <BottomNav active="progress" navigate={navigate} />
      </StaticProgressProvider>,
    )
    const progress = screen.getByRole("button", { name: "Progress" })
    expect(progress.getAttribute("aria-current")).toBe("page")
    expect(screen.queryByRole("button", { name: "Profile" })).toBeNull()
    fireEvent.click(progress)
    expect(navigate).toHaveBeenCalledWith("progress")
    unmount()

    render(<BottomNav active="dashboard" navigate={vi.fn()} />)
    expect(screen.getByRole("button", { name: "Profile" })).toBeTruthy()
    expect(screen.queryByRole("button", { name: "Progress" })).toBeNull()
  })
})
