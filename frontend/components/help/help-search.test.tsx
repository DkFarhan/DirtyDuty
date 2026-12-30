// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react"
import { afterEach, expect, it } from "vitest"
import { HelpSearch } from "./help-search"

afterEach(cleanup)

it("builds the list new when its answers change, and only then", async () => {
  render(<HelpSearch email={null} hint="Search" />)
  const input = screen.getByRole("searchbox", { name: "Search help" })
  const type = (value: string) => fireEvent.change(input, { target: { value } })
  const rows = () => screen.getAllByRole("link").map((row) => row.getAttribute("href"))
  const list = () => screen.getAllByRole("link")[0].parentElement

  type("sw")
  await waitFor(() => expect(rows()).toContain("/help/swap-a-turn"))
  const first = list()
  type("sw ")
  expect(list()).toBe(first)

  type("streak")
  expect(rows()).toContain("/help/how-streaks-work")
  expect(new Set(rows()).size).toBe(rows().length)
  expect(list()).not.toBe(first)
  expect(first!.isConnected).toBe(false)
})
