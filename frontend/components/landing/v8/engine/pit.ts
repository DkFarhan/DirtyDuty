import { MEDIA } from "../content"
import { clamp, lerp } from "./maths"
import type { Stage } from "./stage"

const OBJECTS: [name: string, size: number][] = [
  ["laundry", 1.25],
  ["trash", 1.2],
  ["plates", 1.15],
  ["plant", 1.2],
  ["spray", 0.95],
  ["sponge", 0.8],
  ["plates", 0.8],
  ["trash", 0.85],
  ["sponge", 0.62],
  ["plant", 0.8],
  ["laundry", 0.85],
]

type Body = {
  el: HTMLImageElement
  i: number
  size: number
  r: number
  x: number
  y: number
  vx: number
  vy: number
  a: number
  va: number
}

/** The things that fall behind "Let's settle this.", to drag and throw, or tap on a phone. */
export function createPit({ G, byId, calm, signal }: Stage) {
  const pit = byId("pit")
  const bodies: Body[] = OBJECTS.map(([name, size], i) => {
    const el = new Image()
    el.dataset.src = `${MEDIA}/${name}.webp`
    el.alt = ""
    el.draggable = false
    el.className = "fall"
    pit.append(el)
    return { el, i, size, r: 0, x: 0, y: 0, vx: 0, vy: 0, a: 0, va: 0 }
  })
  let started = false
  /** The pit's width, and the objects' scale, when it was last drawn. */
  let width = 0
  let scale = 0
  let grabbed: Body | null = null

  /** G.f depends on the window's height too. */
  const fitting = () => {
    const W = pit.clientWidth
    return W < 760 || G.f ? 0.5 : clamp(W / 1440, 0.65, 1.1)
  }
  const resize = () => {
    scale = fitting()
    for (const b of bodies) b.r = 80 * b.size * scale
  }

  const drop = () => {
    const W = pit.clientWidth
    resize()
    const u = scale
    for (const b of bodies) {
      b.x = W * (0.08 + (0.84 * ((b.i * 4) % bodies.length)) / (bodies.length - 1))
      b.y = -b.r - b.i * 130 * u
      b.vx = ((b.i % 3) - 1) * 1.5
      b.vy = 0
      b.a = b.i * 40
      b.va = (b.i % 2 ? 1 : -1) * 2
    }
  }

  const tick = () => {
    const W = pit.clientWidth
    const floor = pit.clientHeight + 8
    for (let step = 0; step < 2; step++) {
      for (const b of bodies) {
        if (b === grabbed) continue
        b.vy += 0.34
        b.x += b.vx / 2
        b.y += b.vy / 2
        b.a += b.va / 2
        if (b.y > floor - b.r) {
          b.y = floor - b.r
          if (b.vy > 0) b.vy *= -0.32
          b.vx *= 0.94
          b.va = lerp(b.va, b.vx * 0.9, 0.25)
        }
        if (b.x < b.r) {
          b.x = b.r
          b.vx = Math.abs(b.vx) * 0.6
        }
        if (b.x > W - b.r) {
          b.x = W - b.r
          b.vx = -Math.abs(b.vx) * 0.6
        }
      }
      for (let i = 0; i < bodies.length; i++) {
        for (let j = i + 1; j < bodies.length; j++) {
          const a = bodies[i]
          const b = bodies[j]
          const dx = b.x - a.x
          const dy = b.y - a.y
          const d = Math.hypot(dx, dy) || 1
          const overlap = (a.r + b.r) * 0.92 - d
          if (overlap <= 0) continue
          const nx = dx / d
          const ny = dy / d
          const v = (b.vx - a.vx) * nx + (b.vy - a.vy) * ny
          const share = a === grabbed ? 0 : b === grabbed ? 1 : 0.5
          a.x -= nx * overlap * share * 0.7
          a.y -= ny * overlap * share * 0.7
          b.x += nx * overlap * (1 - share) * 0.7
          b.y += ny * overlap * (1 - share) * 0.7
          if (v >= 0) continue
          const k = -v * 0.62
          if (a !== grabbed) {
            a.vx -= nx * k
            a.vy -= ny * k
          }
          if (b !== grabbed) {
            b.vx += nx * k
            b.vy += ny * k
          }
          a.va *= 0.9
          b.va *= 0.9
        }
      }
      for (const b of bodies) {
        b.vx *= 0.992
        b.va *= 0.985
      }
    }
  }

  const settle = () => {
    width = pit.clientWidth
    drop()
    if (calm.matches) for (let i = 0; i < 700; i++) tick()
  }

  const paint = () => {
    for (const b of bodies) {
      const ratio = (b.el.naturalHeight || 1) / (b.el.naturalWidth || 1)
      const w = b.r * 2 * (ratio < 1 ? 1.05 : 0.95 / Math.sqrt(ratio))
      b.el.style.width = w + "px"
      b.el.style.opacity = "1"
      b.el.style.transform = `translate3d(${b.x - w / 2}px,${b.y - (w * ratio) / 2}px,0) rotate(${b.a}deg)`
    }
  }

  for (const b of bodies) {
    b.el.addEventListener("pointerdown", (event) => {
      if (event.pointerType === "touch") {
        // A finger scrolls the page, so a tap makes it jump instead.
        b.vy = -13
        b.vx = (Math.random() - 0.5) * 12
        b.va = 8
        return
      }
      grabbed = b
      b.el.setPointerCapture(event.pointerId)
    })
    b.el.addEventListener("pointermove", (event) => {
      if (grabbed !== b) return
      const r = pit.getBoundingClientRect()
      const x = event.clientX - r.left
      const y = event.clientY - r.top
      b.vx = (x - b.x) * 0.6
      b.vy = (y - b.y) * 0.6
      b.x = x
      b.y = Math.min(y, pit.clientHeight - b.r)
    })
    for (const type of ["pointerup", "pointercancel"]) {
      b.el.addEventListener(type, () => (grabbed = null))
    }
  }
  signal.addEventListener("abort", () => bodies.forEach((b) => b.el.remove()))
  drop()

  /** Once per frame: starts the fall when the section comes up, and runs it while it shows. */
  return function frame() {
    const r = pit.getBoundingClientRect()
    if (r.top < innerHeight * 0.45 && !started) {
      started = true
      settle()
    }
    // The phone was turned: into the new pit, also while it is off screen, or things lie on the footer.
    const turned = started && (pit.clientWidth !== width || fitting() !== scale)
    if (turned) {
      width = pit.clientWidth
      resize()
      if (calm.matches && !grabbed) settle()
    }
    if (started && (turned || (r.bottom > 0 && r.top < innerHeight))) {
      if (!calm.matches || grabbed) tick()
      paint()
    }
  }
}
