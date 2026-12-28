import { expect, it, vi } from "vitest"
import { viewport } from "@/app/(landing)/layout"

vi.mock("next/font/local", () => ({ default: () => ({ variable: "" }) }))

it("lets the landing page's colours reach behind the camera of a phone on its side", () => {
  expect(viewport.viewportFit).toBe("cover")
})
