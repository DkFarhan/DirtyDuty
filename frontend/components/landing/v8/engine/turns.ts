import { NOTES } from "../content"
import { clamp, lerp, smooth } from "./maths"
import { children, type Stage } from "./stage"

/** 3. Everyone gets a turn; at the end the lime screen shrinks into a sticky note. */
export function turnsScene({ G, byId, film, spot }: Stage) {
  const panels = byId("ps")
  const turns = children(panels)
  const breaks = [...panels.querySelectorAll("br")]
  const backdrop = byId("tbg")
  const intro = byId("intro")
  const objects = byId("tob")
  const pictures = children(objects)
  const lime = byId("lime")
  const limeText = lime.firstElementChild as HTMLElement

  film("take", (p, e, x, T) => {
    const { W, H, V, m } = G
    const f = clamp(p / 0.97) * 5 - 1
    const cx = W / 2
    const textBottom = m ? 108 + W * 0.645 : 0
    // None left on a phone on its side: no picture there, rather than one upside down.
    const room = Math.max(0, H - textBottom - 14)
    const cy = m ? textBottom + room / 2 : H * 0.745
    const R = Math.hypot(W, H)
    const gone = x >= 0.24
    for (const br of breaks) br.style.display = m ? "" : "none"
    for (const el of [backdrop, intro, panels, objects]) {
      el.style.visibility = gone ? "hidden" : "visible"
    }
    turns.forEach((el, i) => {
      const t = smooth(f, i - 0.6, i - 0.12)
      const covered = turns[i + 1] && smooth(f, i + 0.4, i + 0.88) >= 1
      el.style.visibility = gone || t <= 0 || covered ? "hidden" : "visible"
      el.style.clipPath = t < 1 ? `circle(${t * R}px at ${cx}px ${cy}px)` : "none"
    })

    const r = Math.round(f)
    const pulse = Math.sin(clamp((f - (r - 0.4)) / 0.5) * Math.PI)
    const now = f < 0.7 ? 0 : f < 1.7 ? 1 : 2
    const s = (m ? Math.min(0.77, room / 455) : Math.min(1, H / 960, W / 1150)) * (1 + pulse * 0.12)
    const sad = smooth(f, 2.6, 2.9) * (1 - smooth(f, 3.5, 3.8))
    pictures.forEach((el, i) => (el.style.opacity = i === now ? "1" : "0"))
    objects.style.transform = `translate3d(${cx - 220}px,${cy - 220 + Math.sin(T * 1.3) * 8 - pulse * H * 0.03 + sad * H * 0.02 + (1 - smooth(e, 0.35, 1)) * H * 0.4}px,0) rotate(${(f - r) * 30 + Math.sin(T) * 3}deg) scale(${s * (1 - sad * 0.1)})`
    objects.style.filter = sad > 0.01 ? `grayscale(${sad})` : "none"

    const q = smooth(x, 0.24, 0.95)
    const [tx, ty, scale] = spot(2)
    const z = 196 * scale
    lime.style.display = x > 0 ? "block" : "none"
    lime.style.opacity = String(smooth(x, 0, 0.22))
    lime.style.width = lerp(W, z, q) + "px"
    lime.style.height = lerp(V, z, q) + "px"
    lime.style.transform = `translate3d(${lerp(0, tx, q)}px,${lerp(0, ty, q) - Math.sin(q * Math.PI) * H * 0.08}px,0) rotate(${(m ? -7 : NOTES[2].tilt) * q + Math.sin(q * Math.PI) * -9}deg)`
    lime.style.boxShadow = q > 0 ? "0 14px 20px -7px rgba(40,55,57,.42)" : "none"
    limeText.style.opacity = String(smooth(x, 0.62, 0.9))
    limeText.style.transform = `scale(${scale})`
  })
}
