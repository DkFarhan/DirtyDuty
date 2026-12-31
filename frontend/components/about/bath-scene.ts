import { clamp } from "@/components/landing/v8/engine/maths"
import {
  free,
  measure,
  random,
  readLetters,
  resize,
  sharpness,
  SPONGE_PICTURE,
  whileSeen,
  wordIn,
  wordLayer,
} from "./food"

/** The food comes in small parts, this many pieces a frame, so scrolling never waits for it. */
const PIECES_A_FRAME = 60

/** Scrolling pulls a sponge over the dirty word, forwards and backwards, and leaves it clean. */
export function runBath(
  { box, canvas, sheet }: { box: HTMLElement; canvas: HTMLCanvasElement; sheet: HTMLImageElement },
  { calm }: { calm: boolean },
) {
  // With less motion the name is clean.
  if (calm) return () => {}
  const c = canvas.getContext("2d")!
  const layer = wordLayer()
  let bits: ReturnType<typeof readLetters>["bits"] = []
  const suds = Array.from({ length: 46 }, () => ({
    x: random(-0.02, 1.02),
    y: -random(-0.18, 0.82),
    r: random(0.02, 0.085),
  }))
  const sponge = new Image()

  let place = measure(box)
  /** How many pieces lie in the letters, and how much of the word is washed (0 to 1). */
  let lying = 0
  let washed = 0
  let drawn = -1
  let request = 0

  /** Clean once the name has passed the middle of the screen. */
  const goal = () => {
    const { top } = box.getBoundingClientRect()
    return clamp((innerHeight * 0.72 - top) / (innerHeight * 0.5))
  }

  const draw = () => {
    if (!lying || lying < bits.length) return
    const { width, height, left, line, wide, size } = place
    c.clearRect(0, 0, width, height)
    layer.draw(c, place)

    // Everything left of the sponge's edge is clean.
    const edge = left + wide * (washed * 1.24 - 0.1)
    c.globalCompositeOperation = "destination-out"
    c.beginPath()
    c.moveTo(-5, 0)
    for (let y = 0; y <= height; y += 6) c.lineTo(edge + Math.sin(y * 0.05) * size * 0.035, y)
    c.lineTo(-5, height)
    c.fill()
    c.globalCompositeOperation = "source-over"

    for (const bubble of suds) {
      const x = left + bubble.x * wide
      const part = (edge - x) / (wide * 0.34)
      if (part <= 0 || part >= 1) continue
      const r = bubble.r * size * Math.sin(Math.PI * Math.sqrt(part))
      const y = line + (bubble.y - part * 0.06) * size
      c.fillStyle = "rgba(240, 250, 255, 0.93)"
      c.beginPath()
      c.arc(x, y, r, 0, 7)
      c.fill()
      c.strokeStyle = "rgba(150, 205, 240, 0.9)"
      c.lineWidth = Math.max(1, size * 0.005)
      c.stroke()
      c.fillStyle = "#fff"
      c.beginPath()
      c.arc(x - r * 0.35, y - r * 0.35, r * 0.2, 0, 7)
      c.fill()
    }

    if (washed > 0.01 && washed < 0.985 && sponge.naturalWidth) {
      const spongeWidth = size * 0.68
      const spongeHeight = (spongeWidth * sponge.naturalHeight) / sponge.naturalWidth
      c.save()
      c.globalAlpha = Math.min(1, washed * 14, (1 - washed) * 9)
      c.translate(edge + spongeWidth * 0.1, line + (Math.sin(washed * 26) * 0.3 - 0.34) * size)
      c.rotate(Math.cos(washed * 26) * 0.2)
      c.drawImage(sponge, -spongeWidth / 2, -spongeHeight / 2, spongeWidth, spongeHeight)
      c.restore()
    }
    drawn = washed
  }

  const fit = () => {
    place = measure(box)
    const dense = sharpness(place.width, place.height)
    resize(c, place.width, place.height, dense)
    layer.fit(place, dense)
  }
  const add = (count: number) => {
    const until = Math.min(bits.length, lying + count)
    while (lying < until) layer.add(sheet, bits[lying++])
  }

  // A screen ahead, the food gets into the letters.
  const near = new IntersectionObserver(
    (entries) => {
      if (!entries.at(-1)!.isIntersecting) return
      near.disconnect()
      // It may come after the last scrolling: then the name is drawn once more, with it.
      sponge.onload = () => (drawn = -1)
      sponge.src = SPONGE_PICTURE
      bits = readLetters(wordIn(box).word, { food: 3.8 }).bits
      fit()
      const more = () => {
        add(PIECES_A_FRAME)
        if (lying < bits.length) request = requestAnimationFrame(more)
        else {
          washed = goal()
          draw()
        }
      }
      request = requestAnimationFrame(more)
    },
    { rootMargin: "150% 0px" },
  )
  near.observe(box)

  const sizes = new ResizeObserver(() => {
    const next = measure(box)
    if (!lying || (next.width === place.width && next.size === place.size)) return
    cancelAnimationFrame(request)
    lying = 0
    fit()
    add(bits.length)
    washed = goal()
    draw()
  })
  sizes.observe(box)

  const stopFrames = whileSeen(box, (_time, passed) => {
    const left = goal() - washed
    washed = Math.abs(left) < 0.0005 ? goal() : washed + left * Math.min(1, passed * 7)
    // It moves only with the page.
    if (washed !== drawn) draw()
  })
  return () => {
    near.disconnect()
    sponge.onload = null
    sizes.disconnect()
    stopFrames()
    cancelAnimationFrame(request)
    layer.free()
    free([c])
  }
}
