import { CLAIMS } from "../content"
import { back, clamp, hex, lerp, smooth } from "./maths"
import { children, type Stage } from "./stage"

const CORAL = hex("#ff7a5c")

/** 9. Who did it: a claim slams in, and what is written down answers it. */
export function claimsScene({ G, byId, film, byLayout, show }: Stage) {
  const cards = children(byId("z"))
  const backdrop = byId("cbg")
  const heading = byId("wt")

  const scene = film("come", (p, into) => {
    const { W, H, m, f: flat } = G
    const mid = flat ? W * 0.7 : W / 2
    const f = clamp(p / 0.97) * 3
    const hit0 = clamp(into / 0.34)
    const R = Math.hypot(W, H)
    const spread = smooth(into, 0.32, 0.85)
    backdrop.style.clipPath =
      spread < 1 ? `circle(${spread * R}px at ${mid}px ${H * (m ? 0.46 : 0.5)}px)` : "none"
    const reaches = (distance: number) => +(spread * R >= Math.hypot(W / 4, distance))
    const cy = H * (m ? 0.46 : 0.5)
    scene.covers = [{ color: CORAL, top: reaches(cy), bottom: reaches(innerHeight - cy) }]
    backdrop.style.visibility = spread > 0 ? "visible" : "hidden"
    const title = smooth(into, 0.7, 1)
    show(heading, title, `translateY(${(1 - title) * -24}px)`)

    CLAIMS.forEach((_, i) => {
      const claim = cards[i * 2]
      const fact = cards[i * 2 + 1]
      const u = f - i
      const en = i ? back(clamp(u / 0.2)) : 1
      const hit = clamp((u - 0.34) / 0.1)
      const ex = i < 2 ? smooth(u, 0.86, 1.02) : 0
      const side = i % 2 ? 1 : -1
      const w = claim.offsetWidth
      const h = claim.offsetHeight
      const bw = fact.offsetWidth
      const bh = fact.offsetHeight
      const landing = clamp((into - 0.34) / 0.3)
      const jolt =
        !i && into < 1 && into > 0.34 ? Math.sin(landing * Math.PI * 5) * (1 - landing) * 10 : 0
      const settling = clamp((u - 0.44) / 0.12)
      const shake = (hit >= 1 ? Math.sin(settling * Math.PI * 4) * (1 - settling) * 7 : 0) + jolt
      const e = hit * hit
      const h2 = hit0 * hit0
      const drop = i ? 0 : 1 - h2
      show(
        claim,
        (i ? clamp(en * 2) : clamp(hit0 * 4)) * (1 - ex),
        `translate3d(${mid - w / 2 + (m || flat ? 0 : side * W * 0.06) + shake}px,${byLayout(H * 0.28, Math.max(H * 0.445, 192 + h / 2), H * 0.5) - h / 2 - ex * H * 0.25 + (1 - en) * 50 - drop * H * 0.3}px,0) rotate(${side * -2.5 - drop * 14}deg) scale(${i ? 0.7 + 0.3 * en : lerp(2.6, 1, h2)})`,
      )
      ;(claim.lastElementChild as HTMLElement).style.backgroundSize =
        `${smooth(u, 0.42, 0.56) * 100}% .1em`
      const aside = m || flat ? 0 : side * Math.max(0, Math.min(W * 0.07, (W - bw) / 2 - 20))
      show(
        fact,
        clamp(hit * 3) * (1 - ex),
        `translate3d(${mid - bw / 2 - aside + shake * 0.6}px,${H * byLayout(0.73, 0.745, 0.76) - bh / 2 - ex * H * 0.18}px,0) rotate(${lerp(side * 16, side * 2.5, e)}deg) scale(${lerp(2.3, 1, e)})`,
      )
    })
  })
}
