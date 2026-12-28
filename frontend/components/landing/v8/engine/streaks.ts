import { ORBS, orbSentence } from "../content"
import { blend, clamp, hex, lerp, mix, smooth } from "./maths"
import type { Stage } from "./stage"

const CONFETTI = Array.from({ length: 110 }, (_, i) => ({
  x: (i * 0.6180339) % 1,
  speed: 60 + ((i * 37) % 110),
  offset: (i * 0.377) % 1,
  size: 5 + ((i * 7) % 9),
  color: ["#fff6d8", "#b8842f", "#0d8f86", "#d9532f", "#6a55c9"][i % 5],
}))
const COLORS = ORBS.map((orb) => orb.colors.map(hex))

/** 7. The medal becomes the first spark, and every clean week makes the orb grow. */
export function streaksScene({ G, byId, film, byLayout, show, goTo, handover, signal }: Stage) {
  const slider = byId<HTMLInputElement>("weeks")
  const medal = byId("md2")
  const medalFace = medal.firstElementChild as HTMLElement
  const orb = byId("orb")
  const light = byId("lit")
  const heading = byId("ohd")
  const caption = byId("ob2")
  const name = byId("oname")
  const weeks = byId("oweeks")
  const canvas = byId<HTMLCanvasElement>("gold")
  const paint = canvas.getContext("2d")!
  let byHand = false
  let timer: ReturnType<typeof setTimeout> | undefined

  slider.addEventListener(
    "input",
    () => {
      byHand = true
      window.scrollTo(0, goTo("orbs", 0.06 + ((+slider.value - 1) / 51) * 0.76))
      clearTimeout(timer)
      timer = setTimeout(() => (byHand = false), 400)
    },
    { signal },
  )
  signal.addEventListener("abort", () => clearTimeout(timer))

  const scene = film("orbs", (p, e, x, T) => {
    const { W, H, V, f } = G
    const ox = f ? W * 0.72 : W / 2
    const w = 1 + 51 * clamp((p - 0.06) / 0.76)
    const n = Math.round(w)
    let i = 0
    while (i + 1 < ORBS.length && n >= ORBS[i + 1].week) i++
    const next = ORBS.at(i + 1)
    const u = next
      ? smooth(w, next.week - Math.min(3, (next.week - ORBS[i].week) * 0.6), next.week)
      : 0
    const colors = COLORS[i].map((c, j) => mix(c, next ? COLORS[i + 1][j] : c, u))
    const g = smooth(w, 45, 52)
    const inn = smooth(e, 0.72, 1)
    ;["c", "m", "e", "s"].forEach((key, j) => orb.style.setProperty("--" + key, colors[j]))
    const above = heading.offsetTop + heading.offsetHeight
    const below = caption.offsetTop
    const cy = byLayout(H * 0.5, (above + below) / 2, H * 0.46)
    const room = byLayout(
      // As wide as fits beside the text; only a nearly square window has less room than height.
      Math.min(H * 0.8, (W * 0.56) / 1.08),
      Math.min(W * 0.8, (below - above - 40) / 1.08),
      Math.min(W, H * 0.42),
    )
    const d0 = room * 0.24
    const d =
      lerp(d0, room * (1 + g * 0.06), Math.pow((w - 1) / 51, 0.6)) * (1 + Math.sin(T * 1.5) * 0.012)
    show(orb, smooth(e, 0.7, 0.92), `translate3d(${ox - 200}px,${cy - 200}px,0) scale(${d / 400})`)

    const from = handover.medal ?? { x: 0, y: 0, scale: 1 }
    const q = smooth(e, 0.04, 0.8)
    const k = lerp(from.scale, d0 / 184, q)
    const mx = lerp(from.x, ox - 92 * k, q)
    const my = lerp(from.y, cy - 92 * k, q) - Math.sin(q * Math.PI) * H * 0.13
    show(
      medal,
      1 - smooth(e, 0.8, 0.95),
      `translate3d(${mx}px,${my}px,0) scale(${k * (1 + Math.sin(q * Math.PI) * 0.35)})`,
    )
    medalFace.style.transform = `perspective(700px) rotateY(${q * 540}deg)`

    const { style } = scene.stage
    const color = blend([6, 25, 35], [245, 174, 48], g)
    style.background = e < 0.7 ? "transparent" : `rgb(${color})`
    scene.covers = e < 0.7 ? [] : [{ color, top: 1, bottom: 1 }]
    style.color = mix([247, 247, 240], [58, 36, 4], smooth(g, 0.35, 0.6))
    light.style.background = `radial-gradient(circle at ${f ? 65.7 : 50}% 46%,${colors[1]} 0,transparent ${22 + (44 * (w - 1)) / 51}%)`
    light.style.opacity = String(lerp(0.28, 0.8, (w - 1) / 51) * inn)
    const out = 1 - smooth(x, 0, 0.22)
    show(heading, inn * out)
    show(caption, inn * out)
    name.textContent = ORBS[i].name
    weeks.textContent = orbSentence(n, next)
    if (!byHand) slider.value = String(n)
    slider.setAttribute("aria-valuetext", n + " weeks, " + ORBS[i].name)

    if (canvas.width !== W || canvas.height !== V) {
      canvas.width = W
      canvas.height = V
    }
    paint.clearRect(0, 0, W, V)
    if (g > 0.4) {
      paint.globalAlpha = smooth(g, 0.4, 1)
      CONFETTI.forEach((bit, j) => {
        const turn = Math.abs(Math.cos(T * 3 + j))
        paint.save()
        paint.translate(
          bit.x * W + Math.sin(T * 1.6 + j) * 24,
          ((bit.offset * V + T * bit.speed) % (V + 40)) - 20,
        )
        paint.rotate(T * 2 + j)
        paint.fillStyle = bit.color
        paint.fillRect(
          -bit.size / 2,
          -bit.size * 0.3 * turn - 1,
          bit.size,
          bit.size * 0.6 * turn + 2,
        )
        paint.restore()
      })
    }
  })
}
