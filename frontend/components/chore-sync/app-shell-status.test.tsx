// @vitest-environment jsdom

import { cleanup, render, screen } from "@testing-library/react"
import { afterEach, expect, it, vi } from "vitest"
import { AppShellError } from "./app-shell-status"

afterEach(cleanup)

it("says that something went wrong once: the text below the title is only what to do", () => {
  const message = "Something went wrong. Please try again."
  const { rerender } = render(
    <AppShellError message={message} onRetry={vi.fn()} title="Something went wrong" />,
  )
  expect(screen.getByRole("alert").textContent).toBe("Something went wrongPlease try again.")
  rerender(<AppShellError message={message} onRetry={vi.fn()} />)
  expect(screen.getByRole("alert").textContent).toBe(message)
})
