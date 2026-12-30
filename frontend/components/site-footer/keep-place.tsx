"use client"

import { useEffect } from "react"

/** How long scrolling must have stopped before the reader's place is noted, in milliseconds. */
const SETTLED = 120
/** Scrolling this soon after a turn is the page's own. */
const TURNED = 500

/** What the reader looks at: the smallest thing across the middle of the screen, and how far down it. */
function lookingAt() {
  const middle = innerHeight / 2
  const found = [0.2, 0.5, 0.8]
    .flatMap((x) => document.elementsFromPoint(innerWidth * x, middle))
    .filter((el) => !sticks(el))
    .map((el) => ({ el, box: el.getBoundingClientRect() }))
    .sort((a, b) => a.box.height - b.box.height)[0]
  return found && { el: found.el, share: (middle - found.box.top) / found.box.height }
}

/** It keeps its place on the screen while the page scrolls, so it says nothing about where one is. */
function sticks(el: Element) {
  for (let at: Element | null = el; at; at = at.parentElement) {
    if (["fixed", "sticky"].includes(getComputedStyle(at).position)) return true
  }
  return false
}

/**
 * Turning a phone gives the page another length. Safari stays at the same number of pixels, which
 * is another place; this goes back to what was in the middle. (The landing page's engine does it
 * for its scenes itself.) Renders nothing.
 */
export function KeepPlace() {
  useEffect(() => {
    const controller = new AbortController()
    const { signal } = controller
    let place: ReturnType<typeof lookingAt> | null = null
    let width = innerWidth
    let turned = -TURNED
    let timer = 0
    const note = () => {
      if (innerWidth !== width || performance.now() - turned < TURNED) return
      place = scrollY > 0 ? lookingAt() : null
    }
    const goBack = () => {
      if (!place?.el.isConnected) return
      const box = place.el.getBoundingClientRect()
      const top = scrollY + box.top + place.share * box.height - innerHeight / 2
      window.scrollTo({ top, behavior: "instant" })
    }
    window.addEventListener(
      "scroll",
      () => {
        window.clearTimeout(timer)
        timer = window.setTimeout(note, SETTLED)
      },
      { passive: true, signal },
    )
    window.addEventListener(
      "resize",
      () => {
        // Only the browser's bars came or went.
        if (innerWidth === width) return
        width = innerWidth
        turned = performance.now()
        goBack()
        requestAnimationFrame(goBack)
      },
      { signal },
    )
    // From here on the reader moves the page, so nothing takes them back to where they were.
    const moves = () => {
      turned = -TURNED
    }
    for (const input of ["wheel", "touchstart", "pointerdown", "keydown"]) {
      window.addEventListener(input, moves, { passive: true, signal })
    }
    // Safari can report the turn before it knows the new screen height: a page laid out by it changes
    // its length once more.
    const length = new ResizeObserver(() => {
      if (performance.now() - turned < TURNED) goBack()
    })
    length.observe(document.body)
    return () => {
      controller.abort()
      length.disconnect()
      window.clearTimeout(timer)
    }
  }, [])
  return null
}
