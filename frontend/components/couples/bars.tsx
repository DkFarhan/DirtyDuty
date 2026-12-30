"use client"

import { useEffect, useRef } from "react"

/** A section has reached an edge once its round corners have passed it, in pixels. */
const CORNER = 24

/**
 * Phones: the areas behind Safari's bars take the colour of the page at that edge, as on the
 * landing page (components/landing/v8/engine/bars.ts; .edge is in landing.css). Every section with
 * `data-bar` names its colour in --edge; the footer has its background's.
 */
export function Bars() {
  const top = useRef<HTMLElement>(null)
  const bottom = useRef<HTMLElement>(null)
  useEffect(() => {
    const sections = [...document.querySelectorAll<HTMLElement>("[data-bar], footer")]
    const colour = (edge: number, name: string) => {
      const at = sections.findLast(
        (el, index) => !index || el.getBoundingClientRect().top + CORNER <= edge,
      )!
      const style = getComputedStyle(at)
      return (
        style.getPropertyValue(name) || style.getPropertyValue("--edge") || style.backgroundColor
      )
    }
    let frame = 0
    const paint = () => {
      frame = 0
      top.current!.style.backgroundColor = colour(0, "--edge-top")
      bottom.current!.style.backgroundColor = colour(innerHeight, "--edge")
    }
    const soon = () => {
      frame ||= requestAnimationFrame(paint)
    }
    paint()
    const controller = new AbortController()
    const { signal } = controller
    window.addEventListener("scroll", soon, { passive: true, signal })
    window.addEventListener("resize", soon, { signal })
    // Their colours change with the couch, the list and the word.
    const changes = new MutationObserver(soon)
    for (const section of sections) {
      changes.observe(section, { attributes: true, attributeFilter: ["class", "style"] })
    }
    return () => {
      controller.abort()
      changes.disconnect()
      cancelAnimationFrame(frame)
    }
  }, [])
  return (
    <>
      <i
        aria-hidden="true"
        className="edge"
        id="etop"
        ref={top}
        style={{ background: "#ffcfae" }}
      />
      <i
        aria-hidden="true"
        className="edge"
        id="ebot"
        ref={bottom}
        style={{ background: "#ff9d74" }}
      />
    </>
  )
}
