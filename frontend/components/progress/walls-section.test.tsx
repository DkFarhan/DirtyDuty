// @vitest-environment jsdom

import { cleanup, fireEvent, render, screen } from "@testing-library/react"
import { afterEach, describe, expect, it, vi } from "vitest"
import { WallsSection } from "./walls-section"
import { wallsPreview } from "./walls-preview-fixtures"

const colorFor = () => "teal"

describe("monthly walls on Progress", () => {
  afterEach(() => cleanup())

  it("shows last month's three winners with their stats and links to the Hall of Fame", () => {
    const onOpen = vi.fn()
    render(
      <WallsSection
        colorFor={colorFor}
        onOpenHallOfFame={onOpen}
        timeZone="UTC"
        walls={wallsPreview("awarded")}
      />,
    )
    expect(screen.getByText("Sam")).toBeTruthy()
    expect(screen.getByText("860 pts")).toBeTruthy()
    expect(screen.getByText("98% on time")).toBeTruthy()
    expect(screen.getByText("14 helps")).toBeTruthy()
    expect(screen.getByText("November’s winners are announced on Dec 1.")).toBeTruthy()
    fireEvent.click(screen.getByRole("button", { name: "Hall of Fame" }))
    expect(onOpen).toHaveBeenCalled()
  })

  it("gives Former member two lines instead of cutting it off", () => {
    const walls = wallsPreview("awarded")
    walls.fame!.mvp!.member.displayName = "Former member"
    render(<WallsSection colorFor={colorFor} timeZone="UTC" walls={walls} />)
    expect(screen.getByText("Former member").className).toContain("whole")
  })

  it("says plainly when too few people qualified, with no winners", () => {
    render(
      <WallsSection
        colorFor={colorFor}
        timeZone="UTC"
        walls={wallsPreview("not_enough_members")}
      />,
    )
    expect(screen.getByText("No awards for October.")).toBeTruthy()
    expect(screen.queryByText("Sam")).toBeNull()
  })

  it("says when the first winners are named before any month has closed", () => {
    render(
      <WallsSection
        colorFor={colorFor}
        onOpenHallOfFame={() => undefined}
        timeZone="UTC"
        walls={wallsPreview("none_yet")}
      />,
    )
    expect(screen.getByText(/^The first winners are announced on /)).toBeTruthy()
    expect(screen.queryByRole("button", { name: "Hall of Fame" })).toBeNull()
  })

  it("hides the Wall of Shame when the household has it off", () => {
    render(<WallsSection colorFor={colorFor} timeZone="UTC" walls={wallsPreview("awarded")} />)
    expect(screen.queryByText("Wall of Shame")).toBeNull()
    expect(screen.queryByText("Just for fun")).toBeNull()
  })

  it("shows the joke award, or a clean month, when it is on", () => {
    render(<WallsSection colorFor={colorFor} timeZone="UTC" walls={wallsPreview("shame_winner")} />)
    expect(screen.getByText("Dust Bunny of the Month")).toBeTruthy()
    expect(screen.getByText("Rubayet")).toBeTruthy()
    expect(screen.getByText("3 chores")).toBeTruthy()
    cleanup()

    render(<WallsSection colorFor={colorFor} timeZone="UTC" walls={wallsPreview("shame_clean")} />)
    expect(screen.getByText("Clean month, no Dust Bunny.")).toBeTruthy()
  })
})
