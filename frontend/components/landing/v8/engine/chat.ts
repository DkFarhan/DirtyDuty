import { CHAT } from "../content"
import { back, blend, clamp, hex, lerp, mix, smooth } from "./maths"
import { children, type Stage } from "./stage"

const LIME = hex("#c4f94b")
const NIGHT = hex("#061923")
/** On a phone on its side these six are there from the start, right of the title. */
const AT_START: Record<number, [number, number]> = {
  0: [0.72, 0.17],
  1: [0.87, 0.35],
  12: [0.68, 0.41],
  13: [0.82, 0.57],
  5: [0.69, 0.7],
  6: [0.78, 0.87],
}
/** The gradient of #dawn; before its first colour here it fades in from see-through. */
const DAWN = (
  [
    [0.13, "#07303f"],
    [0.26, "#0b5a78"],
    [0.38, "#19a0ab"],
    [0.5, "#6fe0d2"],
    [0.6, "#d6fbf1"],
    [0.66, "#f6fffd"],
  ] as const
).map(([at, color]) => ({ at, color: hex(color) }))

const dawnAt = (share: number) => {
  const i = DAWN.findIndex((stop) => stop.at >= share)
  // Before the first colour or after the last.
  if (i < 1) return DAWN.at(i)!.color
  const [from, to] = [DAWN[i - 1], DAWN[i]]
  return blend(from.color, to.color, (share - from.at) / (to.at - from.at))
}

/** 1. The group chat piles up, gets sucked away, and one reminder is left. */
export function chatScene({ G, byId, film, byLayout, show, handover }: Stage) {
  const bubbles = children(byId("chat"))
  const sizes: { key: string; w: number; h: number }[] = bubbles.map(() => ({
    key: "",
    w: 0,
    h: 0,
  }))
  const one = byId("one")
  const two = byId("two")
  const push = byId("push")
  const blob = byId("blob")
  const dawn = byId("dawn")
  const cue = byId("cue")

  const scene = film("chatf", (pp, _into, x, T) => {
    const { W, H, m, l } = G
    const p = Math.min(1, pp / 0.8)
    const dw = smooth(pp, 0.8, 1)
    const k = byLayout(0.56, 0.6, clamp(W / 1440, 0.7, 1.2))
    /** Room at the sides; on a phone on its side also for its camera. */
    const edge = G.f ? l - 14 : 10
    const g = smooth(p, 0.6, 0.72)
    const n = smooth(p, 0.65, 0.72)
    const shake = smooth(p, 0.34, 0.56) * (1 - g)
    scene.stage.style.background = mix(LIME, NIGHT, n)
    show(one, 1 - smooth(p, 0.44, 0.56), `rotate(${Math.sin(T * 22) * shake * 0.5}deg)`)

    bubbles.forEach((el, i) => {
      const line = CHAT[i]
      const early = G.f ? AT_START[i] : undefined
      const later = i - Object.keys(AT_START).filter((key) => +key < i).length
      const delay = G.f ? later * 0.034 : i * 0.0245
      const at = early ? -1 : 0.03 + delay
      const q = clamp((p - at) / 0.035)
      const [sx, sy] = early ?? (m ? line.phone : line.wide)
      const x0 = sx * W
      const y0 = sy * H
      const d = smooth(p, 0.58 + (i % 5) * 0.008, 0.69 + (i % 5) * 0.008)
      const size = sizes[i]
      const key = `${k}/${W}/${document.fonts.status}`
      if (size.key !== key) {
        el.style.fontSize = line.size * k + "px"
        size.w = el.offsetWidth
        size.h = el.offsetHeight
        size.key = key
      }
      const an = d * d * 2.4
      const cx = W / 2
      const cy = H * 0.68
      const dx = (x0 - cx) * (1 - d)
      const dy = (y0 - cy) * (1 - d)
      const fit = Math.min(1, (W - 20) / size.w)
      let X = cx + dx * Math.cos(an) - dy * Math.sin(an)
      const Y = cy + dx * Math.sin(an) + dy * Math.cos(an)
      if (!d) {
        X = Math.min(W - edge - (size.w * fit) / 2, Math.max(edge + (size.w * fit) / 2, X))
      }
      show(
        el,
        q <= 0 ? 0 : 1 - smooth(d, 0.82, 1),
        `translate3d(${X - size.w / 2}px,${Y - size.h / 2 + (1 - q) * 40}px,0) rotate(${line.tilt + Math.sin(T * 19 + i * 2) * shake * 1.6 + d * 50}deg) scale(${back(q) * fit * (1 - d * 0.9)})`,
      )
    })

    const o = back(clamp((p - 0.685) / 0.07))
    const text = two.lastElementChild as HTMLElement
    const under = Math.max(
      H * (m ? 0.66 : 0.71) - push.offsetHeight / 2,
      text.offsetTop + text.offsetHeight + (G.f ? 16 : 24),
    )
    const place = (handover.push = [
      W / 2 - push.offsetWidth / 2,
      // On a small phone on its side it moves closer to the text rather than below the screen.
      G.f ? Math.min(under, H - push.offsetHeight - 6) : under,
      push.offsetWidth,
      push.offsetHeight,
    ])
    show(
      push,
      clamp(o * 1.4) * (1 - smooth(x, 0.05, 0.2)),
      `translate3d(${place[0]}px,${place[1]}px,0) scale(${lerp(0.3, 1, o)})`,
    )
    push.style.backgroundColor = `rgba(${Math.round(lerp(255, 9, dw))},${Math.round(lerp(255, 52, dw))},${Math.round(lerp(255, 62, dw))},${lerp(0.18, 0.92, dw)})`

    const z = smooth(p, 0.75, 0.85)
    show(two, z, `translateY(${(1 - z) * 40}px)`)
    two.style.color = mix([247, 247, 240], [13, 42, 47], smooth(dw, 0.65, 0.68))
    show(
      blob,
      smooth(p, 0.69, 0.82) * 0.95 * (1 - smooth(dw, 0, 0.4)),
      `translateY(-50%) scale(${0.7 + 0.3 * smooth(p, 0.69, 1)}) rotate(${Math.sin(T * 0.4) * 5}deg)`,
    )
    const risen = dw * (2.7 * G.U + G.V - G.U)
    dawn.style.transform = `translateY(${-risen}px)`
    const [above, below] = [0, innerHeight].map((y) => (y + risen - G.V) / (2.7 * G.U))
    const fadeIn = (share: number) => clamp(share / DAWN[0].at)
    scene.covers = [
      { color: blend(LIME, NIGHT, n), top: 1, bottom: 1 },
      { color: dawnAt(above), top: fadeIn(above), bottom: 0 },
      { color: dawnAt(below), top: 0, bottom: fadeIn(below) },
    ]
    cue.style.opacity = String(1 - smooth(p, 0.01, 0.04))
  })
}
