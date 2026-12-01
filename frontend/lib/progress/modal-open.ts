"use client"

import { useEffect, useState } from "react"

/**
 * Whether something else modal is open (a sheet or dialog): moments wait for it to close. Our own
 * layer is marked data-pg-moment and doesn't count.
 */
export function useOtherModalOpen(active: boolean) {
  const [open, setOpen] = useState(false)
  useEffect(() => {
    if (!active || typeof MutationObserver !== "function") return
    const check = () =>
      setOpen(
        Boolean(
          document.querySelector(
            '[aria-modal="true"]:not([data-pg-moment]), dialog[open]:not([data-pg-moment])',
          ),
        ),
      )
    check()
    const observer = new MutationObserver(check)
    observer.observe(document.body, {
      subtree: true,
      childList: true,
      attributes: true,
      attributeFilter: ["aria-modal", "open"],
    })
    return () => observer.disconnect()
  }, [active])
  return active && open
}
