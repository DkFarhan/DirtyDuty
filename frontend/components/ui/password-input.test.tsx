// @vitest-environment jsdom
import { readFileSync } from "node:fs"
import { resolve } from "node:path"
import { cleanup, fireEvent, render, screen } from "@testing-library/react"
import { afterEach, describe, expect, it } from "vitest"
import { PasswordInput } from "./password-input"
import styles from "./password-input.module.css"

afterEach(cleanup)

describe("PasswordInput", () => {
  it("keeps text clear of the reveal button over a screen's own input padding", () => {
    render(
      <PasswordInput
        aria-label="Password"
        className="screen-input"
        toggleClassName="screen-toggle"
      />,
    )
    const input = screen.getByLabelText<HTMLInputElement>("Password")

    for (const type of ["password", "text"]) {
      expect(input.type).toBe(type)
      expect(input.classList).toContain("screen-input")
      expect(input.classList).toContain(styles.input)
      expect(input.parentElement?.classList).toContain(styles.field)
      fireEvent.click(screen.getByRole("button", { name: /password/ }))
    }

    // Two classes (wrapper > input) outrank a module's single-class padding such as .uiInput
    // or auth .input; 3rem clears the 44px (w-11) button.
    const css = readFileSync(resolve("components/ui/password-input.module.css"), "utf8")
    expect(css).toMatch(/\.field\s*>\s*\.input\s*\{\s*padding-right:\s*3rem;/)
  })
})
