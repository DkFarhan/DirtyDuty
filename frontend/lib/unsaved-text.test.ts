// @vitest-environment jsdom

import { afterEach, beforeEach, describe, expect, it } from "vitest"
import { hasUnsavedText, holdUnsavedForm, watchTyping } from "./unsaved-text"

function type(field: HTMLInputElement | HTMLTextAreaElement, value: string) {
  field.value = value
  field.dispatchEvent(new Event("input", { bubbles: true }))
}

describe("unsaved text", () => {
  let stop = () => {}

  beforeEach(() => {
    stop = watchTyping()
  })

  afterEach(() => {
    stop()
    document.body.replaceChildren()
  })

  it("counts a field typed into, until it is emptied or leaves the page", () => {
    const field = document.body.appendChild(document.createElement("textarea"))
    field.value = "What the server sent"
    expect(hasUnsavedText()).toBe(false)

    type(field, "Half a sentence")
    expect(hasUnsavedText()).toBe(true)
    type(field, "  ")
    expect(hasUnsavedText()).toBe(false)
    type(field, "Again")
    field.remove()
    expect(hasUnsavedText()).toBe(false)
  })

  it("doesn't count a tick box", () => {
    const box = document.body.appendChild(document.createElement("input"))
    box.type = "checkbox"
    type(box, "on")
    expect(hasUnsavedText()).toBe(false)
  })

  it("counts a form with unsaved changes until it lets go, once", () => {
    const first = holdUnsavedForm()
    const second = holdUnsavedForm()
    first()
    first()
    expect(hasUnsavedText()).toBe(true)
    second()
    expect(hasUnsavedText()).toBe(false)
  })
})
