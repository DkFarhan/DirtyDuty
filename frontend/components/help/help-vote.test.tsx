// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { HelpSearch } from "./help-search"
import { HelpVote } from "./help-vote"

const sent = vi.fn()

beforeEach(() => {
  sessionStorage.clear()
  sent.mockReset()
  vi.stubGlobal("fetch", (_: string, init: RequestInit) => {
    sent(JSON.parse(String(init.body)).vote)
    return Promise.resolve(new Response(null, { status: 204 }))
  })
})
afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

const tap = (name: string) => fireEvent.click(screen.getByRole("button", { name }))
const open = () => render(<HelpVote answer="shields" email={null} />)

describe("Was this helpful?", () => {
  it("keeps a Yes when someone comes back to the answer", () => {
    open()
    tap("Yes")
    cleanup()
    open()
    expect(screen.getByText("Good. Thank you.")).toBeTruthy()
    expect(screen.queryByRole("button")).toBeNull()
    expect(sent.mock.calls).toEqual([["YES"]])
  })

  it("still takes the reason after a No, once", () => {
    open()
    tap("No")
    cleanup()
    open()
    tap("It’s wrong")
    cleanup()
    open()
    expect(screen.getByText(/Thank you, that helps/)).toBeTruthy()
    expect(screen.queryByRole("button")).toBeNull()
    expect(sent.mock.calls).toEqual([["NO"], ["WRONG"]])
  })
})

describe("the search", () => {
  it("closes with Escape from a result, back in the field", async () => {
    render(<HelpSearch email={null} hint="Search help" />)
    const field = screen.getByRole("searchbox")
    fireEvent.change(field, { target: { value: "streak" } })
    const [first] = await screen.findAllByRole("link")
    fireEvent.keyDown(field, { key: "ArrowDown" })
    expect(document.activeElement).toBe(first)
    fireEvent.keyDown(first, { key: "Escape" })
    expect(document.activeElement).toBe(field)
    expect(screen.queryByRole("link")).toBeNull()
  })
})
