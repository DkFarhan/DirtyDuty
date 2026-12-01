// @vitest-environment jsdom

import { cleanup, fireEvent, render, screen } from "@testing-library/react"
import { useState } from "react"
import { afterEach, describe, expect, it, vi } from "vitest"
import type { ProgressTitles } from "@/lib/progress/api"
import {
  type TitleSelection,
  type TrophyCaseViewProps,
  type TrophyTab,
  TrophyCaseView,
} from "./trophy-case-view"
import { TITLES_EARNED, TROPHY_EARNED } from "./trophy-preview-fixtures"

afterEach(cleanup)

function Harness({
  titles = TITLES_EARNED,
  initialTab = "medals",
  state = { medals: "ready", titles: "ready" },
  onSelect,
  onRetry = vi.fn(),
  saving = false,
}: {
  titles?: ProgressTitles
  initialTab?: TrophyTab
  state?: TrophyCaseViewProps["state"]
  onSelect?: (key: string | null) => void
  onRetry?: (tab: TrophyTab) => void
  saving?: boolean
}) {
  const [tab, setTab] = useState<TrophyTab>(initialTab)
  const [selection, setSelection] = useState<TitleSelection | null>(null)
  return (
    <TrophyCaseView
      face={["#000", "#fff"]}
      onBack={vi.fn()}
      onRetry={onRetry}
      onSelect={(key) => {
        onSelect?.(key)
        setSelection({ key })
      }}
      onTab={setTab}
      onWear={vi.fn()}
      rankTier={0}
      saveError={null}
      saving={saving}
      selection={selection}
      state={state}
      tab={tab}
      theme="light"
      titles={titles}
      trophy={TROPHY_EARNED}
      viewerName="Alex"
    />
  )
}

describe("TrophyCaseView", () => {
  it("follows the tab pattern: linked panels, roving tabIndex and arrow/Home/End keys", () => {
    render(<Harness />)
    const medals = screen.getByRole("tab", { name: /Medals/ })
    const titles = screen.getByRole("tab", { name: /Titles/ })
    const panel = screen.getByRole("tabpanel")
    expect(medals.getAttribute("aria-controls")).toBe(panel.id)
    expect(panel.getAttribute("aria-labelledby")).toBe(medals.id)
    expect(medals.tabIndex).toBe(0)
    expect(titles.tabIndex).toBe(-1)

    medals.focus()
    fireEvent.keyDown(medals, { key: "ArrowRight" })
    expect(titles.getAttribute("aria-selected")).toBe("true")
    expect(titles.tabIndex).toBe(0)
    expect(document.activeElement).toBe(titles)
    expect(screen.getByRole("tabpanel").getAttribute("aria-labelledby")).toBe(titles.id)

    fireEvent.keyDown(titles, { key: "ArrowRight" }) // wraps
    expect(document.activeElement).toBe(medals)
    fireEvent.keyDown(medals, { key: "End" })
    expect(document.activeElement).toBe(titles)
    fireEvent.keyDown(titles, { key: "Home" })
    expect(document.activeElement).toBe(medals)
  })

  it("keeps a loaded tab usable when the other tab failed, and retries only that one", () => {
    const onRetry = vi.fn()
    render(<Harness onRetry={onRetry} state={{ medals: "ready", titles: "error" }} />)
    expect(screen.getByRole("heading", { name: TROPHY_EARNED.centrepiece!.name })).toBeTruthy()

    fireEvent.click(screen.getByRole("tab", { name: /Titles/ }))
    expect(screen.getByRole("alert").textContent).toContain("We couldn’t load your titles.")
    fireEvent.click(screen.getByRole("button", { name: "Try again" }))
    expect(onRetry).toHaveBeenCalledWith("titles")
  })

  it("lets an explicitly worn title go back to following the suggestion", () => {
    const pinned: ProgressTitles = {
      ...TITLES_EARNED,
      chosenKey: TITLES_EARNED.suggested.key,
      worn: TITLES_EARNED.suggested,
    }
    const onSelect = vi.fn()
    render(<Harness initialTab="titles" onSelect={onSelect} titles={pinned} />)
    const wearName = `Wear ${pinned.suggested.name}`
    // Same title, but switching to the suggestion is still a change to save.
    expect(screen.queryByRole("button", { name: wearName })).toBeNull()

    fireEvent.click(screen.getByRole("button", { name: /Suggested for you/ }))
    expect(onSelect).toHaveBeenCalledWith(null)
    const wear = screen.getByRole("button", { name: wearName }) as HTMLButtonElement
    expect(wear.disabled).toBe(false)
    expect(screen.getByText("Your title will follow the suggestion as it changes.")).toBeTruthy()
  })

  it("hides the wear bar until a different title is picked", () => {
    render(<Harness initialTab="titles" />)
    // Rank chips are "Wear {rank}" buttons too; the bar adds one more.
    const wearButtons = () => screen.queryAllByRole("button", { name: /^Wear / }).length
    const ranks = wearButtons()
    expect(screen.queryByRole("button", { name: "Wear Dish Rookie" })).toBeNull()

    fireEvent.click(screen.getByRole("button", { name: /Dish Rookie/ }))
    expect(screen.getByRole("button", { name: "Wear Dish Rookie" })).toBeTruthy()
    expect(wearButtons()).toBe(ranks + 1)
    // Picking what is worn again hides it.
    fireEvent.click(screen.getByRole("button", { name: /Most Reliable/ }))
    expect(wearButtons()).toBe(ranks)
  })

  it("takes no new pick while a save is pending", () => {
    const onSelect = vi.fn()
    render(<Harness initialTab="titles" onSelect={onSelect} saving />)
    const suggested = screen.getByRole("button", { name: /Suggested for you/ })
    const card = screen.getByRole("button", { name: /Dish Rookie/ })
    const rank = screen.getByRole("button", { name: "Wear Rookie" })
    for (const option of [suggested, card, rank]) {
      expect((option as HTMLButtonElement).disabled).toBe(true)
      fireEvent.click(option)
    }
    expect(onSelect).not.toHaveBeenCalled()
  })
})
