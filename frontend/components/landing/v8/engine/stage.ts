import { NOTES } from "../content"
import type { Cover } from "./bars"
import { clamp } from "./maths"

/** One geometry for every screen size. The text column always ends before the phone starts. */
export type Geometry = {
  /** Width and height of a stage; `H` is the visible height the page is laid out for. */
  W: number
  V: number
  H: number
  /** One screen of scrolling (100svh). The same as H, except on a phone on its side. */
  U: number
  /** Phone layout. */
  m: boolean
  /** A phone on its side: text on the left, picture on the right. */
  f: boolean
  /** The room its camera needs at the sides. */
  side: number
  /** The size of the plate there. */
  dish: number
  /** Where the medal's phone stands on a phone on its side. */
  qy: number
  /** The phone picture's scale and place. */
  s: number
  px: number
  py: number
  /** The text column's left edge and width, and the narrower one beside the plate. */
  l: number
  tw: number
  w1: number
  /** Where the sticky notes and the readers start on the Board. */
  ny: number
  wy: number
}

/**
 * Draws one scene. `p` is how far through it the reader is, `into` and `out` how far it has come in
 * and gone out (all 0 to 1), and `time` runs in seconds for idle movement.
 */
type Draw = (p: number, into: number, out: number, time: number) => void

export type Scene = {
  el: HTMLElement
  stage: HTMLElement
  draw: Draw
  leave?: () => void
  /** Scroll distances in hundredths of a screen, and where the section starts on the page. */
  i: number
  c: number
  o: number
  top: number
  /** Which scene lies over which. */
  z: number
  on?: boolean
  /** What colours the screen's edges, bottom layer first; set by {@link draw}. */
  covers: Cover[]
  /** Draw once more even while off screen (after a resize). */
  stale: boolean
}

export type Rect = [left: number, top: number, width: number, height: number]

export type Stage = ReturnType<typeof createStage>

/** A phone on its side; landing.css has the same query. */
const FLAT = "(orientation: landscape) and (max-height: 500px) and (max-width: 1000px)"

/** What the scenes share: the page's elements, its geometry, and the ends of their hand-overs. */
export function createStage(root: HTMLElement, signal: AbortSignal) {
  const byId = <T extends HTMLElement = HTMLElement>(id: string) => {
    const el = document.getElementById(id)
    if (!el) throw new Error(`The landing page has no #${id}`)
    return el as T
  }
  const calm = window.matchMedia("(prefers-reduced-motion: reduce)")
  const scenes: Scene[] = []
  const G: Geometry = {
    W: 0,
    V: 0,
    H: 0,
    U: 0,
    m: false,
    f: false,
    side: 0,
    dish: 0,
    qy: 0,
    s: 1,
    px: 0,
    py: 0,
    l: 0,
    tw: 0,
    w1: 0,
    ny: 0,
    wy: 0,
  }
  /** The value for the layout in use: a phone on its side, an upright phone, or a wider screen. */
  const byLayout = <T>(flat: T, phone: T, wide: T): T => {
    if (G.f) return flat
    return G.m ? phone : wide
  }
  const css = (el: Element, name: string) => +getComputedStyle(el).getPropertyValue(name)

  /** What is visible now: on its side a phone loses a third of its height to the browser's bars. */
  const visible = () => G.V - byId("bv").offsetHeight

  /** Lays the page out for G.H. */
  const place = () => {
    const { W, H, f, m } = G
    const side = (G.side = parseFloat(getComputedStyle(byId("dv")).paddingLeft) || 0)
    const l = (G.l = byLayout(Math.max(24, side + 14), 18, Math.max(26, (W - 1260) / 2)))
    G.s = m ? Math.min(0.92, (W * 0.84) / 408) : Math.min(1, (H - 112) / 862, (W * 0.42) / 408)
    G.px = m ? (W - 408 * G.s) / 2 : W - l - 408 * G.s - (W > 1180 ? 56 : 0)
    // No room for a text under the title: the styles hide it, and the phone stays higher up.
    const tiny = m && H < 610
    G.py = m ? Math.max(H * 0.268, 88 + W * 0.275) + (tiny ? 0 : 46) : (H - 862 * G.s) / 2 + 36
    G.tw = m ? W - 36 : G.px - l - 44
    G.w1 = m ? W - 36 : W * 0.36
    G.qy = G.py
    if (f) {
      const room = W - 2 * l
      G.s = Math.min(0.74, (room * 0.385) / 408)
      G.px = W - l - 408 * G.s - 8
      G.py = 20
      G.qy = H * 0.46 - 329 * G.s
      G.tw = G.px - l - 24
      G.dish = Math.min(H * 0.92, room * 0.47)
      G.w1 = room - G.dish - 30
    }
    root.style.setProperty("--h", H + "px")
    root.classList.toggle("tiny", tiny)
    // A small phone on its side while the browser's bars show: no room for some of the texts.
    root.classList.toggle("low", f && H < 275)
    root.style.setProperty("--l", l + "px")
    root.style.setProperty("--tw", G.tw + "px")
    root.style.setProperty("--w1", G.w1 + "px")
    root.style.setProperty("--ty", H - 66 + "px")
    const b1 = byId("b1")
    const b2 = byId("b2")
    G.ny = Math.min(H - 150, Math.max(H * 0.59, b1.offsetTop + b1.offsetHeight + 34))
    G.wy = Math.min(H - 262, Math.max(H * 0.55, b2.offsetTop + b2.offsetHeight + 26))
  }

  const measure = () => {
    const stage = root.querySelector<HTMLElement>(".stage")!
    const before = `${G.f}/${G.W}/${G.V}`
    G.W = stage.clientWidth
    G.V = stage.clientHeight
    G.U = G.V - parseFloat(getComputedStyle(byId("dv")).height || "0")
    G.f = matchMedia(FLAT).matches
    G.m = G.W <= 760 && !G.f
    const same = before === `${G.f}/${G.W}/${G.V}`
    // The bars alone changed: follow() goes there calmly.
    if (!same || !G.f) G.H = G.f ? visible() : G.U
    place()
    for (const scene of scenes) {
      scene.c = css(scene.el, "--c")
      scene.top = scene.el.offsetTop
      scene.stale = true
    }
  }

  /** On its side: grows or shrinks with the browser's bars, a step per frame. Whether it moved. */
  const follow = () => {
    if (!G.f) return false
    const missing = visible() - G.H
    if (!missing) return false
    G.H = calm.matches || Math.abs(missing) < 1 ? G.H + missing : G.H + missing * 0.2
    place()
    for (const scene of scenes) scene.stale = true
    return true
  }

  return {
    root,
    signal,
    calm,
    scenes,
    G,
    byId,
    byLayout,
    measure,
    follow,
    /** Bounds the scenes hand to the next one; null until they have been drawn. */
    handover: {
      push: null as Rect | null,
      lastCard: (): DOMRect | null => null,
      medal: null as { x: number; y: number; scale: number } | null,
    },
    film(id: string, draw: Draw) {
      const el = byId(id)
      const scene: Scene = {
        el,
        stage: el.firstElementChild as HTMLElement,
        draw,
        i: css(el, "--i"),
        c: css(el, "--c"),
        o: css(el, "--o"),
        z: css(el, "--z"),
        covers: [],
        top: el.offsetTop,
        stale: true,
      }
      scenes.push(scene)
      return scene
    },
    show(el: HTMLElement, opacity: number, transform?: string) {
      el.style.opacity = String(opacity)
      el.style.visibility = opacity < 0.01 ? "hidden" : "visible"
      if (transform != null) el.style.transform = transform
    },
    /** Shows only a rounded box of a full-screen element. */
    box(el: HTMLElement, l: number, t: number, w: number, h: number, r: number) {
      el.style.clipPath = `inset(${t}px ${G.W - l - w}px ${G.V - t - h}px ${l}px round ${r}px)`
    },
    /** Puts a phone picture in its place. */
    phone(el: HTMLElement) {
      el.style.transform = `translate3d(${G.px}px,${G.py}px,0) scale(${G.s})`
    },
    /** The scroll position a share {@link q} of the way through a scene. */
    goTo(id: string, q: number) {
      const scene = scenes.find((s) => s.el.id === id)
      return scene ? scene.top + ((scene.i + scene.c * q) * G.U) / 100 : 0
    },
    /** Where a sticky note rests on the Board, and its scale. */
    spot(i: number): [x: number, y: number, scale: number] {
      const { W, H, s, py, l, tw } = G
      if (G.f) {
        // Beside the phone, under the text, so that nothing hides where they land.
        const text = byId("b1")
        const top = text.offsetTop + text.offsetHeight + 22
        const k = clamp(Math.min((H - top - 16) / 196, (tw - 4) / 3 / 208), 0.4, 0.8)
        const z = 196 * k
        const gap = Math.min(46, (tw - 4 - 3 * z) / 2)
        return [l + 2 + i * (z + gap), top + (H - top - 12 - z) / 2 + [0, 3, -1][i], k]
      }
      if (G.m) {
        const a = py + (9 + 312) * s
        const k = clamp((H - a - 34) / 215, 0.6, 0.94)
        const z = 196 * k
        return [W / 2 - z / 2 + [0, 13, -13][i], Math.max(a + 18, H - z - 24 - [6, 14, 0][i]), k]
      }
      return [
        l + NOTES[i].x * tw * (tw > 560 ? 0.95 : 0.98),
        G.ny + [0, 0.03, 0][i] * H,
        Math.min(1, tw / 620, (H - G.ny - 14) / 215),
      ]
    },
  }
}

export const children = (el: Element) => [...el.children] as HTMLElement[]
