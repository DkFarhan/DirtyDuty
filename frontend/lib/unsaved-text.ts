/**
 * Whether a reload now would lose something the person typed: a form that says it has unsaved
 * changes (useUnsavedChangesWarning), or a text field still on the page with text typed into it.
 */
let dirtyForms = 0
const typedInto = new Set<HTMLInputElement | HTMLTextAreaElement>()

/** A form with unsaved changes; call the result once they are saved or dropped. */
export function holdUnsavedForm() {
  dirtyForms += 1
  let held = true
  return () => {
    if (held) dirtyForms -= 1
    held = false
  }
}

const NOT_TEXT = new Set(["button", "checkbox", "color", "file", "radio", "range", "submit"])

/** Notes the fields typed into from now on. Returns how to stop. */
export function watchTyping() {
  const onInput = ({ target }: Event) => {
    const isText =
      target instanceof HTMLTextAreaElement ||
      (target instanceof HTMLInputElement && !NOT_TEXT.has(target.type))
    if (!isText) return
    // Fields that have left the page meanwhile.
    for (const field of typedInto) if (!field.isConnected) typedInto.delete(field)
    typedInto.add(target)
  }
  document.addEventListener("input", onInput, true)
  return () => {
    document.removeEventListener("input", onInput, true)
    typedInto.clear()
  }
}

export function hasUnsavedText() {
  return (
    dirtyForms > 0 || [...typedInto].some((field) => field.isConnected && field.value.trim() !== "")
  )
}
