// @vitest-environment jsdom

import { cleanup, render } from "@testing-library/react"
import { afterEach, expect, it, vi } from "vitest"
import { SiteFooter } from "./site-footer"

// Only the logo's movement and the scroll place, which need a real page.
vi.mock("./footer-logo-motion", () => ({ FooterLogoMotion: () => null }))

afterEach(cleanup)

it("names no year, which would be wrong from the next January", () => {
  const { container } = render(<SiteFooter address="/about" />)
  const line = container.querySelector(".c")?.textContent
  expect(line).toBe("© DirtyDuty. All rights reserved.")
  expect(container.textContent).not.toMatch(/\b20\d\d\b/)
})
