"use client"

import { useEffect } from "react"
import { trackVisit } from "@/lib/analytics"

/** Counts the visit, as the landing page does. Renders nothing. */
export function Visit() {
  useEffect(() => {
    // An installed app is on its way to sign-in (see app/(landing)/layout.tsx).
    if (!document.documentElement.hidden) trackVisit()
  }, [])
  return null
}
