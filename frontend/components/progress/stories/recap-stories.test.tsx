// @vitest-environment jsdom

import { cleanup, fireEvent, render, screen } from "@testing-library/react"
import { afterEach, describe, expect, it, vi } from "vitest"
import { RecapStories } from "./recap-stories"
import { RECAP_PREVIEW_NOW, recapPreview } from "./stories-preview-fixtures"

afterEach(() => {
  cleanup()
})

function renderRecap(onClose = vi.fn(), solo = false, quests = true) {
  render(
    <RecapStories
      colorFor={() => "teal"}
      householdName="The Common Room"
      inline={{ theme: "dark" }}
      now={RECAP_PREVIEW_NOW}
      onClose={onClose}
      recap={recapPreview("CLEAN", solo, quests)}
      timeZone="UTC"
      viewerId="user-alex"
    />,
  )
  return onClose
}

function title() {
  return screen.getByRole("heading", { level: 2 }).textContent
}

/** Taps the card area at a fraction of its width (jsdom has no layout, so the box is given). */
function tap(fraction: number) {
  const stage = screen
    .getByText(/A clean week|done\.|You came|records|this week/)
    .closest("[data-direction]")!.parentElement!
  stage.getBoundingClientRect = () =>
    ({ left: 0, width: 400, top: 0, height: 600, right: 400, bottom: 600 }) as DOMRect
  fireEvent.click(stage, { clientX: 400 * fraction })
}

describe("RecapStories", () => {
  it("goes forward on the right half and ArrowRight, back on the left half and ArrowLeft", () => {
    renderRecap()
    expect(title()).toBe("A clean week.")
    tap(0.8)
    expect(title()).toBe("94% done.")
    fireEvent.keyDown(screen.getByRole("dialog"), { key: "ArrowRight" })
    expect(title()).toBe("You came 2nd.")
    tap(0.2)
    expect(title()).toBe("94% done.")
    fireEvent.keyDown(screen.getByRole("dialog"), { key: "ArrowLeft" })
    expect(title()).toBe("A clean week.")
    // No going back past the first card, and no auto-advance.
    tap(0.1)
    expect(title()).toBe("A clean week.")
  })

  it("closes from the X, Escape, Done and See Progress", () => {
    const onClose = renderRecap()
    fireEvent.click(screen.getByRole("button", { name: "Close" }))
    expect(onClose).toHaveBeenLastCalledWith()
    fireEvent.keyDown(document, { key: "Escape" })
    expect(onClose).toHaveBeenCalledTimes(2)

    for (let i = 0; i < 3; i++) fireEvent.keyDown(screen.getByRole("dialog"), { key: "ArrowRight" })
    expect(title()).toBe("Two new records.")
    fireEvent.click(screen.getByRole("button", { name: "Done" }))
    expect(onClose).toHaveBeenLastCalledWith()
    fireEvent.click(screen.getByRole("button", { name: "See Progress" }))
    expect(onClose).toHaveBeenLastCalledWith("progress")
  })

  it("has no house or ranking card in a solo home", () => {
    renderRecap(vi.fn(), true)
    fireEvent.keyDown(screen.getByRole("dialog"), { key: "ArrowRight" })
    expect(title()).toBe("Two new records.")
    expect(screen.getByText("Card 2 of 2")).toBeTruthy()
  })

  it("keeps the arrow keys working when a card change removes the focused button", () => {
    renderRecap(vi.fn(), true)
    const dialog = screen.getByRole("dialog")
    screen.getByRole("button", { name: /Tap to continue/ }).focus()
    fireEvent.click(screen.getByRole("button", { name: /Tap to continue/ }))
    expect(title()).toBe("Two new records.")
    expect(document.activeElement).toBe(dialog)

    // Back to the first card from a focused "Done": focus returns to the dialog again.
    screen.getByRole("button", { name: "Done" }).focus()
    fireEvent.keyDown(dialog, { key: "ArrowLeft" })
    expect(title()).toBe("A clean week.")
    expect(document.activeElement).toBe(dialog)
    fireEvent.keyDown(document.activeElement!, { key: "ArrowRight" })
    expect(title()).toBe("Two new records.")
  })

  it("shows the week's quests on the first card, and nothing for a week without quests", () => {
    renderRecap()
    const panel = screen.getByTestId("recap-quests")
    expect(panel.textContent).toContain("2 of 3 done")
    expect(panel.textContent).toContain("+40 points")
    expect(panel.textContent).toContain("This week: 3 new quests are waiting.")
    cleanup()

    renderRecap(vi.fn(), false, false)
    expect(screen.queryByTestId("recap-quests")).toBeNull()
  })
})
