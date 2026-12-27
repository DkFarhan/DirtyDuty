"use client"

import { useEffect } from "react"
import { trackVisit } from "@/lib/analytics"
import { startLanding } from "./engine"

/** Starts the page's scroll engine, and counts the visit. Renders nothing. */
export function LandingMotion() {
  useEffect(() => {
    // An installed app is on its way to sign-in (see app/(landing)/layout.tsx).
    if (document.documentElement.hidden) return
    trackVisit()
    return startLanding(document.body)
  }, [])
  return null
}
