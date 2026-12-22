"use client"

import { useEffect } from "react"

/**
 * While {@link dirty}, the browser asks before a reload or closing the tab would drop the form's
 * unsaved changes (F40): a reload reopens the screen behind a form, not the draft. The app's own
 * Back and Cancel ask with the form's "Discard?" dialog instead.
 */
export function useUnsavedChangesWarning(dirty: boolean) {
  useEffect(() => {
    if (!dirty) return
    const warn = (event: BeforeUnloadEvent) => {
      event.preventDefault()
      // Older browsers need returnValue set to show the prompt.
      event.returnValue = ""
    }
    window.addEventListener("beforeunload", warn)
    return () => window.removeEventListener("beforeunload", warn)
  }, [dirty])
}
