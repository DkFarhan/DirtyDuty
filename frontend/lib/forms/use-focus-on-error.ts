"use client"

import { useCallback, useEffect, useRef, useState } from "react"

/**
 * After a failed submit, moves focus to the first invalid field in the form, or else to its
 * error message ({@code role="alert"} with {@code tabIndex={-1}}), so keyboard and screen-reader
 * users land on what went wrong.
 */
export function useFocusOnError<T extends HTMLElement = HTMLFormElement>() {
  const containerRef = useRef<T>(null)
  const [request, setRequest] = useState(0)

  useEffect(() => {
    if (request === 0) return
    const container = containerRef.current
    if (!container) return
    const target =
      container.querySelector<HTMLElement>('[aria-invalid="true"]') ??
      container.querySelector<HTMLElement>('[role="alert"]')
    target?.focus()
  }, [request])

  const focusError = useCallback(() => setRequest((current) => current + 1), [])
  return { containerRef, focusError }
}
