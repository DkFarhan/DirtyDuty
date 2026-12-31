import {
  anyPiece,
  drawPiece,
  foodSize,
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
  type Bit,
  type Canvas,
} from "./food"

const RED = "#d5380f"
/** The food fills the word in about this many seconds. */
const FILLED = 6.6

/**
 * The six drips, always from the same letters of "Dirty": from which one, how far along its flat
 * bottom, how wide, how long (in the size of the name) and after how many seconds.
 */
const DRIPS = [
  { letter: 0, along: 0.16, wide: 15, long: 0.36, after: 2.6 },
  { letter: 0, along: 0.74, wide: 11, long: 0.19, after: 4.4 },
  { letter: 2, along: 0.5, wide: 13, long: 0.27, after: 3.4 },
  { letter: 3, along: 0.2, wide: 10, long: 0.15, after: 5 },
  { letter: 3, along: 0.82, wide: 15, long: 0.33, after: 3 },
  { letter: 4, along: 0.5, wide: 14, long: 0.25, after: 3.8 },
]

/** Food on its way into the letters: when it falls, how long it takes, how it turns meanwhile. */
type Falling = Bit & { at: number; takes: number; spin: number; lies: boolean }

/**
 * Food falls and fills the word, sauce runs out of it, and drop after drop falls into the red below.
 * Wiping with the mouse or a finger cleans the letters, and the food comes back.
 */
export function runMess(
  { box, canvas, sheet }: { box: HTMLElement; canvas: HTMLCanvasElement; sheet: HTMLImageElement },
  { calm, again }: { calm: boolean; again: boolean },
) {
  const c = canvas.getContext("2d")!
  const { word } = wordIn(box)
  const layer = wordLayer()
  const { bits, bottoms } = readLetters(word, { food: 3.6 })
  const food: Falling[] = bits
    .map((bit) => ({ bit, order: random(-0.16, 0.16) - bit.y }))
    .sort((a, b) => a.order - b.order)
    .map(({ bit }, i) => ({
      ...bit,
      at: 0.2 + FILLED * (i / bits.length) ** 0.9,
      takes: random(0.55, 0.8),
      spin: random(-3, 3),
      lies: false,
    }))
  // Some fall past the letters into the red, and swim there. Their x is a share of the width.
  const swimmers = Array.from({ length: 60 }, () => ({
    piece: anyPiece(0.04),
    x: random(0, 1),
    turn: random(0, 2 * Math.PI),
    at: random(1, 11),
    sway: random(0, 6),
    size: random(0.7, 1),
  }))
  const drips = DRIPS.map(({ letter, along, wide, long, after }) => {
    const { from, to, y } = bottoms[letter]
    return {
      x: from + (to - from) * along,
      y,
      wide,
      long,
      /** It starts to run, lets the next drop go, and let the last one go. */
      at: after,
      next: after + random(3, 5),
      last: -9,
    }
  })
  const drops: { x: number; y: number; radius: number; speed: number }[] = []
  const ripples: { x: number; at: number }[] = []

  let place = measure(box)
  let now = 0
  /** Where the words under the letters begin: the drips stop above them. */
  let words: { left: number; right: number; top: number }[] = []

  const surface = () => place.height - Math.min(74, place.height * 0.085)
  const wave = (x: number, time: number) => {
    let y = surface() + 14 + Math.sin(x * 0.009 + time * 1.1) * 10
    y += Math.sin(x * 0.021 - time * 1.6) * 5
    for (const ripple of ripples) {
      const age = time - ripple.at
      const away = (x - ripple.x) / 46
      y += 15 * Math.exp(-age * 2.6 - away * away) * Math.cos(age * 11)
    }
    return y
  }

  const land = (bit: Falling) => {
    bit.lies = true
    layer.add(sheet, bit)
  }
  /** Everything as it is after a while: the letters full, the drips long. */
  const fill = () => {
    food.forEach(land)
    for (const swimmer of swimmers) swimmer.at = Math.min(swimmer.at, now - 9)
    for (const drip of drips) drip.at = Math.min(drip.at, now - 30)
  }

  /** Fits the scene to the first screen as it is laid out now. */
  const fit = (full: boolean) => {
    const before = place
    place = measure(box)
    const dense = sharpness(place.width, place.height)
    resize(c, place.width, place.height, dense)
    const at = box.getBoundingClientRect()
    words = [...box.querySelectorAll("[data-intro] > *")].map((el) => {
      const { left, right, top } = el.getBoundingClientRect()
      return { left: left - at.left - 14, right: right - at.left + 14, top: top - at.top }
    })
    // Drops on their way go on from where they are now.
    for (const drop of drops) {
      drop.x += place.left - before.left
      drop.y += place.line - before.line
    }
    if (full || place.size !== before.size) {
      layer.fit(place, dense)
      if (full) fill()
    }
  }

  const drawDrips = (time: number) => {
    const { left, line, size } = place
    const scale = foodSize(size)
    for (const drip of drips) {
      const age = time - drip.at
      if (age < 0) continue
      const x = left + drip.x * size
      const y = line + drip.y * size - 3
      const wide = drip.wide * scale * 1.2
      const end = words.reduce(
        (low, { left, right, top }) =>
          x > left && x < right && top > y ? Math.min(low, top - 8) : low,
        surface(),
      )
      const most = Math.max(8, Math.min(end - y - wide / 1.2, drip.long * size))
      const long = most * (1 - Math.exp(-age / 2.4))
      const r = (wide / 2) * (1 - 0.32 * Math.exp((drip.last - time) * 1.3))
      drawDrip(c, { x, y, r, long, scale })
      if (time > drip.next) {
        drip.next = time + random(2.6, 5.5)
        drip.last = time
        drops.push({ x, y: y + long + r, radius: r * 0.85, speed: 0 })
      }
    }
  }

  const drawDrops = (time: number, passed: number) => {
    c.fillStyle = RED
    for (let i = drops.length; i--;) {
      const drop = drops[i]
      drop.speed += 1500 * passed
      drop.y += drop.speed * passed
      if (drop.y > wave(drop.x, time)) {
        drops.splice(i, 1)
        ripples.push({ x: drop.x, at: time })
        if (ripples.length > 8) ripples.shift()
        continue
      }
      c.beginPath()
      c.ellipse(drop.x, drop.y, drop.radius * 0.85, drop.radius * 1.35, 0, 0, 7)
      c.fill()
    }
  }

  const drawSwimmers = (time: number) => {
    const scale = foodSize(place.size)
    const inside: (() => void)[] = []
    for (const { piece, x: share, turn, at, sway, size: own } of swimmers.slice(
      0,
      Math.round(place.width / 62),
    )) {
      const age = time - at
      if (age < 0) continue
      const x = 10 + share * (place.width - 20)
      const y = wave(x, time)
      const size = scale * own
      const part = Math.min(1, age / 0.9)
      if (part < 1) {
        const fallen = { x, y: -40 + (y + 40) * part * part, turn: turn + (1 - part) * 3, size }
        drawPiece(c, sheet, piece, fallen)
        continue
      }
      const since = age - 0.9
      inside.push(() =>
        drawPiece(c, sheet, piece, {
          x: x + Math.sin(time * 0.4 + sway) * 10,
          y: y - 4 * scale + Math.exp(-since * 2.4) * Math.sin(since * 9) * 22 * scale,
          turn: turn + Math.sin(time * 0.8 + sway) * 0.25,
          size,
        }),
      )
    }
    inside.forEach((draw) => draw())
  }

  const drawRed = (time: number) => {
    const { width, height } = place
    c.fillStyle = RED
    c.beginPath()
    c.moveTo(0, height + 2)
    for (let x = 0; x <= width + 12; x += 12) c.lineTo(x, wave(x, time))
    c.lineTo(width + 12, height + 2)
    c.fill()
  }

  const draw = (time: number, passed: number) => {
    now = time
    c.clearRect(0, 0, place.width, place.height)
    drawDrips(time)
    drawDrops(time, passed)
    const { left, line, size } = place
    const inAir: Falling[] = []
    for (const bit of food) {
      if (bit.lies) continue
      if (time >= bit.at + bit.takes) land(bit)
      else if (time > bit.at) inAir.push(bit)
    }
    layer.draw(c, place)
    for (const bit of inAir) {
      const part = (time - bit.at) / bit.takes
      drawPiece(c, sheet, bit.piece, {
        x: left + bit.x * size,
        y: -40 + (line + bit.y * size + 40) * part * part,
        turn: bit.turn + (1 - part) * bit.spin,
        size: foodSize(size),
      })
    }
    drawSwimmers(time)
    drawRed(time)
  }

  /** Cleans a circle around a point on the first screen. */
  const wipe = (x: number, y: number) => {
    const { left, line, size } = place
    const radius = Math.max(30, size * 0.13)
    const [inX, inY] = [x - left, y - line]
    layer.wipe(inX, inY, radius)
    for (const bit of food) {
      if (bit.lies && Math.hypot(bit.x * size - inX, bit.y * size - inY) < radius + 6) {
        bit.lies = false
        bit.at = now + random(1.6, 3.4)
      }
    }
    for (const drip of drips) {
      const [dripX, dripY] = [drip.x * size, drip.y * size]
      if (Math.abs(dripX - inX) >= radius || now < drip.at) continue
      if (inY < dripY - size * 0.25 || inY > dripY + drip.long * size + radius) continue
      drip.at = now + random(3.6, 5.5)
      drip.next = drip.at + random(3, 5)
    }
  }

  // Before the shape shows, so the letters are never without a colour of their own.
  fit(false)
  layer.fit(place, sharpness(place.width, place.height))
  if (calm || again) fill()
  // Nothing moves, so nothing lets go either.
  if (calm) for (const drip of drips) drip.next = Infinity
  draw(0, 0)
  box.dataset.filled = ""

  const { width, height } = place
  let known = `${width} ${height} ${place.size}`
  const sizes = new ResizeObserver(() => {
    const next = measure(box)
    const key = `${next.width} ${next.height} ${next.size}`
    if (key === known) return
    known = key
    // The browser's bars came or went, or the phone was turned: here at once, before it shows.
    fit(next.size !== place.size || next.width !== place.width)
    draw(now, 0)
  })
  sizes.observe(box)
  sizes.observe(word)

  const stopFrames = calm ? undefined : whileSeen(box, draw)
  const stopSponge = calm ? undefined : sponge(box, canvas.dataset.sponge!, wipe)
  return () => {
    sizes.disconnect()
    stopFrames?.()
    stopSponge?.()
    delete box.dataset.filled
    layer.free()
    free([c])
  }
}

/** Sauce that runs down from x, y: {@link long} as far as it got, {@link r} half as wide. */
function drawDrip(
  c: Canvas,
  { x, y, r, long, scale }: { x: number; y: number; r: number; long: number; scale: number },
) {
  const colour = c.createLinearGradient(0, y, 0, y + long + 1)
  colour.addColorStop(0, "#b32d0a")
  colour.addColorStop(1, RED)
  c.fillStyle = colour
  c.beginPath()
  c.moveTo(x - r * 2, y - 5 * scale)
  c.quadraticCurveTo(x - r * 0.8, y + 4 * scale, x - r * 0.75, y + long * 0.5)
  c.lineTo(x - r, y + long)
  c.arc(x, y + long, r * 1.12, Math.PI, 0, true)
  c.lineTo(x + r * 0.75, y + long * 0.5)
  c.quadraticCurveTo(x + r * 0.8, y + 4 * scale, x + r * 2, y - 5 * scale)
  c.fill()
  // The light on it.
  c.fillStyle = "rgba(255, 205, 160, 0.7)"
  c.beginPath()
  c.ellipse(x - r * 0.4, y + long - r * 0.1, r * 0.2, r * 0.55, 0, 0, 7)
  c.fill()
}

/** The sponge under the finger or the mouse, near the name. */
function sponge(box: HTMLElement, className: string, wipe: (x: number, y: number) => void) {
  const picture = new Image()
  picture.src = SPONGE_PICTURE
  picture.alt = ""
  picture.className = className
  box.append(picture)
  const name = wordIn(box).word.parentElement!
  const controller = new AbortController()
  const { signal } = controller
  let last: { x: number; y: number } | null = null

  const lift = () => {
    last = null
    delete picture.dataset.wipes
  }
  const move = ({ clientX, clientY }: PointerEvent) => {
    const { left, right, top, bottom } = name.getBoundingClientRect()
    if (clientY < top - 30 || clientY > bottom + 10 || clientX < left - 40 || clientX > right + 40)
      return lift()
    const at = box.getBoundingClientRect()
    const [x, y] = [clientX - at.left, clientY - at.top]
    const from = last ?? { x, y }
    const lean = Math.max(-18, Math.min(18, (x - from.x) * 0.8))
    picture.dataset.wipes = ""
    picture.style.transform = `translate(${x}px,${y}px) translate(-50%,-50%) rotate(${lean}deg)`
    // A fast move leaves no gaps.
    const steps = Math.max(1, Math.hypot(x - from.x, y - from.y) / 18)
    for (let i = 1; i <= steps; i++) {
      wipe(from.x + ((x - from.x) * i) / steps, from.y + ((y - from.y) * i) / steps)
    }
    last = { x, y }
  }
  box.addEventListener("pointermove", move, { signal })
  box.addEventListener("pointerleave", lift, { signal })
  return () => {
    controller.abort()
    picture.remove()
  }
}
