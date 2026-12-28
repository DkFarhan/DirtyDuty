import { MEDIA } from "../content"
import { hex, lerp, smooth } from "./maths"
import type { Stage } from "./stage"

const BACKDROP = hex("#04111a")

/** 2. The product film grows out of the notification. Returns what loads the right version of it. */
export function filmScene({ G, byId, film, box, calm, handover, signal }: Stage) {
  const video = byId<HTMLVideoElement>("mv")
  const button = byId<HTMLButtonElement>("vb")
  const grain = byId("gr")
  const backdrop = byId("fbg")
  const frame = byId("fr")
  let version: string | null = null
  let handled = false
  let on = false

  // React leaves `muted` out of the server's HTML, and phones only start a muted film by themselves.
  video.muted = true
  const label = () => {
    button.textContent = video.paused ? "Play" : "Pause"
  }
  button.addEventListener(
    "click",
    () => {
      handled = true
      if (video.paused) video.play().catch(() => {})
      else video.pause()
    },
    { signal },
  )
  video.addEventListener("play", label, { signal })
  video.addEventListener("pause", label, { signal })
  // The film's last seconds are light.
  video.addEventListener(
    "timeupdate",
    () => button.classList.toggle("lt", video.currentTime > 16.9),
    { signal },
  )
  label()
  // Reduced motion turned on meanwhile stops a film that started by itself.
  calm.addEventListener(
    "change",
    () => {
      if (calm.matches && !handled) video.pause()
    },
    { signal },
  )

  const start = () => {
    if (handled || calm.matches) return
    video.currentTime = 0
    video.play().catch(() => {})
  }

  const portrait = () => (G.W <= 760 ? 0.64 : 0.8)
  const fit = (ratio: number): [w: number, h: number] => {
    const h = Math.min(G.H - 104, (G.W - 28) / ratio)
    return [h * ratio, h]
  }
  const area = ([w, h]: [number, number]) => w * h

  /** The film's place on the screen. */
  const placed = (): [x: number, y: number, w: number, h: number] => {
    const { W, H } = G
    // On its side: all the height, between the camera and the other edge, a little cropped if need be.
    if (G.f) return [G.side, 0, Math.min(W - 2 * G.side, H * 2.35), H]
    const wide = fit(16 / 9)
    const tall = fit(portrait())
    const [w, h] = area(wide) >= area(tall) ? wide : tall
    return [(W - w) / 2, 84 + (H - 104 - h) / 2, w, h]
  }

  const scene = film("vid", (_p, e, x) => {
    const { W, H, V } = G
    const [vx, vy, vw, vh] = placed()
    for (const { style } of [grain, video]) {
      style.left = vx + "px"
      style.top = vy + "px"
      style.width = vw + "px"
      style.height = vh + "px"
    }
    button.style.right = W - vx - vw + 18 + "px"
    button.style.bottom = V - vy - vh + 18 + "px"

    const q = smooth(e, 0.12, 1)
    const r = handover.push ?? [W * 0.3, H * 0.7, W * 0.4, 80]
    box(
      frame,
      lerp(r[0], vx, q),
      lerp(r[1], vy, q),
      lerp(r[2], vw, q),
      lerp(r[3], vh, q),
      G.f ? lerp(26, 0, q) : 26,
    )
    const shade = smooth(e, 0.45, 1) * (1 - smooth(x, 0.02, 0.4))
    backdrop.style.opacity = String(shade)
    scene.covers = [{ color: BACKDROP, top: shade, bottom: shade }]
    frame.style.opacity = String(smooth(e, 0.05, 0.2))
    frame.style.transform = x
      ? `translate3d(0,${-smooth(x, 0.1, 1) * H * 1.15}px,0) scale(${1 - smooth(x, 0, 0.6) * 0.42}) rotate(${-smooth(x, 0, 1) * 7}deg)`
      : "none"
    button.style.opacity = String(smooth(e, 0.9, 1) * (1 - smooth(x, 0, 0.1)))

    const want = e > 0.35 && x < 0.7
    if (want && !on) {
      on = true
      if (version) start()
    }
    if (!want && on) {
      on = false
      video.pause()
    }
  })
  scene.leave = () => {
    on = false
    video.pause()
  }

  signal.addEventListener("abort", () => {
    video.pause()
    video.removeAttribute("src")
    video.load()
  })

  return function load() {
    const wide = G.f || area(fit(16 / 9)) >= area(fit(portrait()))
    const upright = G.W <= 760 ? "small" : "tall"
    const name = wide ? "wide" : upright
    if (name === version) return
    const first = !version
    const playing = !first && !video.paused
    const at = video.currentTime
    version = name
    video.poster = `${MEDIA}/poster-${name}.jpg`
    video.src = `${MEDIA}/film-${name}.mp4`
    // The page opened right at the film (a reload): its scene was drawn before it had a source.
    if (first && on) start()
    // The window's shape changed: the same film goes on in its other version.
    if (!first) video.currentTime = at
    if (playing && on) video.play().catch(() => {})
  }
}
