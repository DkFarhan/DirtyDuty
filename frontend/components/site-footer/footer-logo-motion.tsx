"use client"

import { useEffect } from "react"
import { footerLogo } from "./logo-motion"

/** Moves the footer's logo on pages without the landing page's engine. Renders nothing. */
export function FooterLogoMotion() {
  useEffect(() => {
    const draw = footerLogo()
    const calm = matchMedia("(prefers-reduced-motion: reduce)")
    let frame = 0
    const moved = () => {
      frame ||= requestAnimationFrame(() => {
        frame = 0
        draw(calm.matches)
      })
    }
    const stop = () => {
      window.removeEventListener("scroll", moved)
      window.removeEventListener("resize", moved)
    }
    // Half a screen ahead, and once more on the way out: a jump past the logo leaves it complete.
    const near = new IntersectionObserver(
      (entries) => {
        stop()
        if (entries.at(-1)!.isIntersecting) {
          window.addEventListener("scroll", moved, { passive: true })
          window.addEventListener("resize", moved)
        }
        moved()
      },
      { rootMargin: "50% 0px" },
    )
    near.observe(document.getElementById("mark")!)
    return () => {
      near.disconnect()
      stop()
      cancelAnimationFrame(frame)
    }
  }, [])
  return null
}
