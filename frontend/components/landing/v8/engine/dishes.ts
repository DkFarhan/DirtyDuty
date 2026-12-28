import { MEDIA } from "../content"
import { blend, clamp, lerp, smooth } from "./maths"
import type { Rect, Stage } from "./stage"

/** The sponge's way over the plate (1000 x 1000), row by row. */
const ROWS = 9
const PATH: [x: number, y: number][] = []
for (let i = 0; i < ROWS; i++) {
  const R = 440
  const y = -R + ((i + 0.5) * 2 * R) / ROWS
  const x = Math.sqrt(Math.max(0, 470 * 470 - y * y)) * 1.04
  const [from, to] = i % 2 ? [x, -x] : [-x, x]
  for (let k = 0; k <= 24; k++) {
    const u = k / 24
    PATH.push([500 + lerp(from, to, u), 500 + y + (u - 0.5) * 46 + Math.sin(u * 9) * 16])
  }
}

const BUBBLES = Array.from({ length: 70 }, (_, i) => ({
  at: i / 70,
  angle: i * 2.4,
  r: 9 + ((i * 37) % 30),
  d: 20 + ((i * 53) % 95),
}))

/**
 * 6. The last notification opens into the plate, and the clean plate becomes the medal. Returns
 * what loads the dirt on the plate.
 */
export function dishesScene({
  G,
  byId,
  root,
  scenes,
  film,
  box,
  byLayout,
  show,
  handover,
  signal,
}: Stage) {
  const plate = byId("plate")
  const plateShadow = byId("sh")
  const canvas = byId<HTMLCanvasElement>("cv")
  const paint = canvas.getContext("2d")!
  const suds = byId<HTMLCanvasElement>("suds")
  const foam = suds.getContext("2d")!
  const sponge = byId("spg")
  const picture = byId("ph")
  const medal = picture.querySelector<HTMLElement>(".mdl")!
  const glints = [...root.querySelectorAll<HTMLElement>(".glint")]
  const t1 = byId("t1")
  const t3 = byId("t3")
  const mess = new Image()
  let ready = false
  let wiped = -1
  let card: Rect | null = null

  mess.addEventListener(
    "load",
    () => {
      ready = true
      wiped = -1
      for (const scene of scenes) scene.stale = true
    },
    { signal },
  )

  /** Draws the dirt, less what the sponge has passed over at {@link q}. */
  const wipe = (q: number) => {
    if (!ready || q === wiped || (q > 0 && q < 1 && Math.abs(q - wiped) < 0.0004)) return
    wiped = q
    canvas.style.opacity = String(1 - smooth(q, 0.93, 0.995))
    paint.globalCompositeOperation = "source-over"
    paint.clearRect(0, 0, 1000, 1000)
    if (q >= 1) return
    paint.drawImage(mess, 42, 42, 916, 916)
    if (q <= 0) return
    paint.globalCompositeOperation = "destination-out"
    paint.lineCap = paint.lineJoin = "round"
    const n = q * (PATH.length - 1)
    for (const [width, alpha] of [
      [214, 0.45],
      [190, 0.6],
      [168, 1],
    ]) {
      paint.globalAlpha = alpha
      paint.lineWidth = width
      paint.beginPath()
      PATH.forEach(([x, y], i) => {
        if (i > n) return
        const odd = Math.floor(i / 25) % 2 === 1
        if (i % 25 === 0) {
          const start = x + (odd ? 160 : -160)
          if (i) paint.lineTo(start, y)
          else paint.moveTo(start, y)
        }
        paint.lineTo(x, y)
        if (i % 25 === 24 && i + 1 <= n) paint.lineTo(x + (odd ? -160 : 160), y)
      })
      paint.stroke()
    }
    paint.globalAlpha = 1
  }

  const scene = film("wash", (p, e, x) => {
    const { W, H, V, m, s, px, l, w1, qy } = G
    const { stage } = scene
    const q = clamp((p - 0.02) / 0.56)
    const day = smooth(p, 0.4, 0.58)
    const night = smooth(p, 0.68, 0.78)
    const color =
      night > 0
        ? blend([118, 233, 222], [6, 25, 35], night)
        : blend([255, 201, 60], [118, 233, 222], day)
    stage.style.background = `rgb(${color})`
    if (e < 1) {
      const last = handover.lastCard()
      if (last?.width) card = [last.left, last.top, last.width, last.height]
      const r = card ?? [W * 0.6, H * 0.6, 300, 80]
      const o = smooth(e, 0.1, 0.85)
      box(
        stage,
        lerp(r[0], 0, o),
        lerp(r[1], 0, o),
        lerp(r[2], W, o),
        lerp(r[3], V, o),
        lerp(24, 0, o),
      )
      const opacity = smooth(e, 0.02, 0.16)
      stage.style.opacity = String(opacity)
      scene.covers = [
        {
          color,
          top: lerp(r[1], 0, o) < 4 ? opacity : 0,
          bottom: lerp(r[1] + r[3], V, o) > innerHeight - 4 ? opacity : 0,
        },
      ]
    } else {
      stage.style.clipPath = "none"
      stage.style.opacity = "1"
      scene.covers = [{ color, top: 1, bottom: 1 }]
    }

    const X0 = byLayout(W - l - H * 0.92, W / 2, l + w1 + (W > 1000 ? 10 : 14))
    const top = m ? 76 + t1.offsetHeight + 20 : 0
    // Never below 0 (a phone on its side): the canvas throws on a negative radius.
    const big = byLayout(
      H * 0.92,
      Math.max(0, Math.min(W * 0.94, H - top - 26)),
      Math.min(H * 1.14, (W - X0) * 1.38),
    )
    const k = smooth(p, 0.68, 0.84)
    const rise = lerp(V + 60, qy, smooth(p, 0.66, 0.82))
    const py = rise + smooth(x, 0.1, 0.7) * H * 0.9
    const mx = px + 204 * s
    const my = rise + 329 * s
    const D = lerp(big, 184 * s, k)
    const X = lerp(m ? W * 0.5 : X0 + big / 2, mx, k)
    const Y =
      lerp(byLayout(H * 0.5, top + (H - top - 14) / 2, H * 0.55), my, k) -
      Math.sin(k * Math.PI) * H * 0.05
    handover.medal = { x: px + 112 * s, y: qy + 237 * s, scale: s }

    const pop = 1 + Math.sin(clamp((p - 0.6) / 0.07) * Math.PI) * 0.035
    plate.style.transform = `translate3d(${X - (D * pop) / 2}px,${Y - (D * pop) / 2}px,0) scale(${(D * pop) / 1000})`
    plate.style.opacity = String(1 - smooth(p, 0.83, 0.89))
    plateShadow.style.opacity = String(1 - k)
    wipe(q)
    picture.style.transform = `translate3d(${px}px,${py}px,0) scale(${s})`
    medal.style.opacity = x > 0 ? "0" : "1"
    glints.forEach((glint, i) => {
      const t = clamp((p - 0.585 - i * 0.02) / 0.08)
      const z = Math.sin(t * Math.PI)
      show(
        glint,
        z,
        `translate3d(${X + [-0.27, 0.24, 0.02][i] * D}px,${Y + [-0.2, -0.05, 0.27][i] * D}px,0) rotate(${t * 60}deg) scale(${z * [1.1, 0.8, 0.6][i] * (m ? 0.7 : 1)})`,
      )
    })

    const n = q * (PATH.length - 1)
    const i = Math.floor(n)
    const a = PATH[i]
    const b = PATH[Math.min(PATH.length - 1, i + 1)]
    const u = n - i
    const f = D / 1000
    const out = smooth(p, 0.57, 0.64)
    const SX = X - D / 2 + lerp(a[0], b[0], u) * f + out * W * 0.5
    const SY = Y - D / 2 + lerp(a[1], b[1], u) * f - out * H * 0.35
    const w = big * (m ? 0.33 : 0.27)
    sponge.style.width = w + "px"
    show(
      sponge,
      1 - smooth(out, 0.7, 1),
      `translate3d(${SX - w / 2}px,${SY - w * 0.36}px,0) rotate(${Math.sin(n * 0.55) * 13 + out * 60}deg)`,
    )

    const r = Math.min(2, devicePixelRatio || 1)
    if (suds.width !== Math.round(W * r) || suds.height !== Math.round(V * r)) {
      suds.width = Math.round(W * r)
      suds.height = Math.round(V * r)
    }
    foam.setTransform(r, 0, 0, r, 0, 0)
    foam.clearRect(0, 0, W, V)
    if (q > 0 && k < 0.02) {
      for (const bubble of BUBBLES) {
        const at = bubble.at * (PATH.length - 1)
        const age = n - at
        if (age < 0 || age > 34) continue
        const j = PATH[Math.floor(at)]
        const cx = X - D / 2 + (j[0] + Math.cos(bubble.angle) * bubble.d) * f
        const cy = Y - D / 2 + (j[1] + Math.sin(bubble.angle) * bubble.d * 0.8) * f - age * 0.5
        foam.globalAlpha = (1 - age / 34) * 0.9
        foam.fillStyle = "rgba(255,255,255,.62)"
        foam.beginPath()
        foam.arc(cx, cy, bubble.r * f * (1 + age * 0.02) * 1.5, 0, 7)
        foam.fill()
        foam.strokeStyle = "#fff"
        foam.lineWidth = 1.5
        foam.stroke()
      }
    }

    const o1 = smooth(e, 0.6, 1) * (1 - smooth(p, 0.6, 0.68))
    const o3 = smooth(p, 0.78, 0.88) * (1 - smooth(x, 0.05, 0.4))
    const half = t1.offsetHeight / 2
    show(t1, o1, `translateY(${byLayout(Math.max(62, H * 0.53 - half), 76, H * 0.55 - half)}px)`)
    show(t3, o3, `translateY(${m ? 76 : H * 0.52 - t3.offsetHeight / 2 + (1 - o3) * 30}px)`)
  })

  return function loadMess() {
    if (!mess.src) mess.src = `${MEDIA}/mess.webp`
  }
}
