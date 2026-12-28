import { RANKING } from "../content"
import { back, clamp, hex, lerp, smooth } from "./maths"
import { children, type Stage } from "./stage"

/** The highest bar: the gold screen becomes it. */
const WINNER = 1
const BACKDROP = hex("#0b2f3a")
const GOLD = hex(RANKING[WINNER].color)

/** 8. The gold drains into the winner's bar. */
export function rankingScene({ G, byId, film, byLayout, show }: Stage) {
  const bars = children(byId("bars"))
  const gold = byId("gb")
  const backdrop = byId("rbk")
  const text = byId("kt")
  const belt = byId("belt")

  const scene = film("rank", (_p, e) => {
    const { W, H, V, m, l, tw } = G
    const gap = 12
    const bx = byLayout(W * 0.56, 18, l + tw + 44)
    const bw = m ? W - 36 : W - l - bx
    const w = (bw - gap * 2) / 3
    const base = byLayout(H - 70, Math.min(H * 0.78, H - 152), H * 0.8)
    const highest = byLayout(
      base - 22,
      Math.min(H * 0.36, base - 76 - text.offsetHeight - 18),
      H * 0.56,
    )
    const q = smooth(e, 0.34, 0.9)
    backdrop.style.opacity = e >= 0.3 ? "1" : "0"
    const shine = smooth(e, 0, 0.26)
    gold.style.opacity = String(shine)
    gold.style.background = RANKING[WINNER].color
    gold.style.width = lerp(W, w, q) + "px"
    gold.style.height = lerp(V, highest, q) + "px"
    gold.style.transform = `translate3d(${lerp(0, bx + w + gap, q)}px,${lerp(0, base - highest, q)}px,0)`
    gold.style.borderRadius = `${lerp(0, 24, q)}px ${lerp(0, 24, q)}px 0 0`
    scene.covers = [
      { color: BACKDROP, top: +(e >= 0.3), bottom: +(e >= 0.3) },
      {
        color: GOLD,
        top: lerp(0, base - highest, q) < 4 ? shine : 0,
        bottom: lerp(V, base, q) > innerHeight - 4 ? shine : 0,
      },
    ]
    bars.forEach((bar, i) => {
      const winner = i === WINNER
      const h = highest * RANKING[i].height
      const o = winner ? smooth(e, 0.86, 0.95) : back(clamp((e - 0.68 - i * 0.04) / 0.25))
      bar.style.width = w + "px"
      bar.style.height = h + "px"
      bar.style.opacity = String(winner ? o : clamp(o * 3))
      bar.style.transform = `translate3d(${bx + i * (w + gap)}px,${base - h}px,0) scaleY(${winner ? 1 : o})`
    })
    const t = smooth(e, 0.62, 1)
    show(
      text,
      t,
      `translateY(${byLayout(62, 76, H * 0.5 - text.offsetHeight / 2 - H * 0.04) + (1 - t) * 26}px)`,
    )
    show(belt, t)
  })
}
