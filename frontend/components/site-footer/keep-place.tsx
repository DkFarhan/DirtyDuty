"use client"

import { useEffect } from "react"
import { scrollerOf } from "@/lib/scroller"

/** How long scrolling must have stopped before the reader's place is noted, in milliseconds. */
const SETTLED = 120
/** Scrolling this soon after a turn is the page's own. */
const TURNED = 500

/** Something on the screen: which part of it ({@link share}) stands how far down ({@link at}). */
type Place = { el: Element; share: number; at: number }

/**
 * What the reader looks at: the field they are typing in, or else the smallest thing across the
 * middle of the screen. Nothing at the very top, which is still the top after a turn.
 */
function lookingAt(): Place | null {
  const field = document.activeElement
  if (field?.matches("input, textarea")) {
    const box = field.getBoundingClientRect()
    const at = (box.top + box.height / 2) / innerHeight
    if (at > 0 && at < 1) return { el: field, share: 0.5, at }
  }
  // A little above and below too: the middle itself may be the gap between two cards.
  const found = [0.5, 0.45, 0.55]
    .flatMap((at) =>
      [0.2, 0.5, 0.8]
        .flatMap((x) => document.elementsFromPoint?.(innerWidth * x, innerHeight * at) ?? [])
        .map((el) => ({ el, at, box: el.getBoundingClientRect() })),
    )
    .filter(({ el }) => !sticks(el) && scrollerOf(el).scrollTop > 0)
    .sort((a, b) => a.box.height - b.box.height)[0]
  if (!found) return null
  const { el, at, box } = found
  return { el, share: (at * innerHeight - box.top) / box.height, at }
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
 * is another place; this goes back to what was in the middle. For the public pages and the app. (The
 * landing page's engine does it for its scenes itself.) Renders nothing.
 */
export function KeepPlace() {
  useEffect(() => {
    const controller = new AbortController()
    const { signal } = controller
    let place: Place | null = null
    let width = innerWidth
    let turned = -TURNED
    let timer = 0
    const note = () => {
      if (innerWidth !== width || performance.now() - turned < TURNED) return
      place = lookingAt()
    }
    const goBack = () => {
      if (!place?.el.isConnected) return
      const box = place.el.getBoundingClientRect()
      const top = box.top + place.share * box.height - place.at * innerHeight
      scrollerOf(place.el).scrollBy({ top, behavior: "instant" })
    }
    // Once isn't enough: Safari can report the turn before it knows the new screen height, and in a
    // long list the browser only guesses how high the cards out of sight are.
    let frame = 0
    const hold = () => {
      cancelAnimationFrame(frame)
      if (signal.aborted || performance.now() - turned >= TURNED) return
      goBack()
      frame = requestAnimationFrame(hold)
    }
    // Captured, because what scrolls inside the page tells only itself.
    for (const moved of ["scroll", "focusin"]) {
      window.addEventListener(
        moved,
        () => {
          window.clearTimeout(timer)
          timer = window.setTimeout(note, SETTLED)
        },
        { capture: true, passive: true, signal },
      )
    }
    window.addEventListener(
      "resize",
      () => {
        // Only the browser's bars came or went.
        if (innerWidth === width) return
        width = innerWidth
        turned = performance.now()
        hold()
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
    return () => {
      controller.abort()
      window.clearTimeout(timer)
    }
  }, [])
  return null
}
