import { hex, lerp } from "./maths"
import type { Stage } from "./stage"

/**
 * A colour lying over the whole screen or part of it, and how opaque it is at either edge. The
 * bottom edge is where the screen ends right now (`innerHeight`): lower while Safari's bar is small.
 */
export type Cover = { color: number[]; top: number; bottom: number }

const LIME = hex("#c4f94b")
const NIGHT = hex("#061923")

/**
 * Phones: tells Safari which colour the page has at its top and bottom edge. Safari 26 and later
 * paints the areas behind its bars in the background colour of a fixed element at that edge, so two
 * strips (.edge) carry the colours, masked so that they never show themselves.
 *
 * To make both bars always dark instead: don't call this, and give .edge the colour var(--night).
 */
export function createBars({ G, byId, scenes }: Stage) {
  const strips = [byId("etop"), byId("ebot")]
  const end = byId("end")
  const footer = end.querySelector("footer")!
  const byLayer = [...scenes].sort((a, b) => a.z - b.z)
  const written = ["", ""]

  /** Once per frame, after the scenes: lays their colours over each other, bottom layer first. */
  return function frame() {
    if (!G.m && !G.f) return
    const covers = byLayer.flatMap((scene) => (scene.on ? scene.covers : []))
    // The end isn't a scene: it scrolls over the last one, with round corners.
    for (const [el, color] of [
      [end, LIME],
      [footer, NIGHT],
    ] as const) {
      const top = el.getBoundingClientRect().top + 24
      covers.push({ color, top: +(top <= 0), bottom: +(top <= innerHeight) })
    }
    strips.forEach((strip, i) => {
      let color = LIME
      for (const cover of covers) {
        const opacity = i ? cover.bottom : cover.top
        color = color.map((value, j) => lerp(value, cover.color[j], opacity))
      }
      const css = `rgb(${color.map(Math.round)})`
      if (css === written[i]) return
      written[i] = css
      strip.style.backgroundColor = css
    })
  }
}
