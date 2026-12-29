"use client"

import { useEffect } from "react"

const calm = () => matchMedia("(prefers-reduced-motion: reduce)").matches
const behavior = () => (calm() ? "auto" : "smooth")

/**
 * The topics and messages open and close by themselves (they are <details>). This adds what a page
 * without JavaScript goes without: a link such as /help#chores opens its topic, and what opens is
 * brought into view.
 */
export function HelpFront() {
  useEffect(() => {
    const topicInAddress = () => {
      // Every topic's id is plain letters and hyphens: nothing to decode.
      const topic = document.getElementById(location.hash.slice(1))
      if (!(topic instanceof HTMLDetailsElement)) return
      topic.open = true
      topic.scrollIntoView({ block: "start" })
    }
    topicInAddress()

    const opened = (event: Event) => {
      const box = event.target
      if (!(box instanceof HTMLDetailsElement)) return
      const { top, bottom } = box.getBoundingClientRect()
      if (box.id) {
        const open = box.open ? `#${box.id}` : location.hash === `#${box.id}` ? "" : location.hash
        // So Back from an answer finds the same topic open.
        history.replaceState(history.state, "", location.pathname + location.search + open)
        if (box.open && top < 10) scrollBy({ top: top - 20, behavior: behavior() })
      } else if (box.open && (top < 10 || bottom > innerHeight - 20)) {
        box.scrollIntoView({
          behavior: behavior(),
          block: bottom - top > innerHeight - 40 || innerWidth < 900 ? "start" : "center",
        })
      }
    }
    // "toggle" doesn't bubble.
    document.addEventListener("toggle", opened, true)
    window.addEventListener("hashchange", topicInAddress)
    return () => {
      document.removeEventListener("toggle", opened, true)
      window.removeEventListener("hashchange", topicInAddress)
    }
  }, [])
  return null
}
