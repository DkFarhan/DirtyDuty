import { BIG_PIECES, SMALL_PIECES } from "./food-pieces"

/*
 * What the two scenes with food share. Everything about the letters is measured in the size of the
 * name (1 is its font size), from the word's left edge and the line it stands on. So the same food
 * lies in the letters at every size, also after the phone was turned.
 */

export const FOOD_PICTURE = "/about/food.webp"
export const SPONGE_PICTURE = "/about/sponge.webp"

/** How large the food is for a name of size 1. */
const FOOD_SIZE = 0.8 / 330
/** The letters are read at this size, in pixels: fine enough for the food and the drips. */
const READ = 100
/** The room around the word that its layer has: beside it, above and below its line. */
const BESIDE = 0.05
const ABOVE = 1
const BELOW = 0.35
/** A canvas gets at most this many pixels, and never more than the screen has: phones have little
    memory for them. */
const MOST_PIXELS = 5_000_000

export type Canvas = CanvasRenderingContext2D
/** A piece of food in the letters: which one, its middle and how far it is turned. */
export type Bit = { piece: number[]; x: number; y: number; turn: number }
/** The flat bottom of a letter: from, to and how deep it is. */
type Bottom = { from: number; to: number; y: number }

export const random = (from: number, to: number) => from + Math.random() * (to - from)

function pieces(numbers: number[]) {
  return Array.from({ length: numbers.length / 4 }, (_, i) => numbers.slice(i * 4, i * 4 + 4))
}
const SMALL = pieces(SMALL_PIECES)
const BIG = pieces(BIG_PIECES)

/** Any piece of food; {@link big} is how often it is a big one, from 0 to 1. */
export function anyPiece(big: number) {
  const from = Math.random() < big ? BIG : SMALL
  return from[Math.floor(Math.random() * from.length)]
}

async function picture(address: string) {
  const image = new Image()
  image.src = address
  await image.decode()
  return image
}
let food: Promise<HTMLImageElement> | undefined

/** The food, once it and the font of {@link word} are there. Fails if the picture can't load. */
export async function loadFood(word: Element) {
  food ??= picture(FOOD_PICTURE)
  // Only the page's own font: its stand-in is one of the device's, and asking for one that isn't
  // there (Arial, on Android) fails. Without the font, the canvas has the page's stand-in too.
  const [family] = getComputedStyle(word).fontFamily.split(",")
  const [sheet] = await Promise.all([
    food,
    document.fonts.load(`700 ${READ}px ${family}`, "Dirty").catch(() => []),
  ])
  return sheet
}

/** Draws one piece with its middle at x, y; {@link size} 1 is as in the picture. */
export function drawPiece(
  c: Canvas,
  sheet: HTMLImageElement,
  [left, top, width, height]: number[],
  { x, y, turn, size }: { x: number; y: number; turn: number; size: number },
) {
  c.save()
  c.translate(x, y)
  c.rotate(turn)
  c.scale(size, size)
  c.drawImage(sheet, left, top, width, height, -width / 2, -height / 2, width, height)
  c.restore()
}

/** The parts of a scene, by the marks the page gives them (about-page.tsx). */
export function wordIn(box: Element) {
  const word = box.querySelector<HTMLElement>("[data-word]")!
  return { word, baseline: word.querySelector("[data-baseline]")! }
}

/** What fills the letters: the food in them, and where each letter's bottom is flat. */
export function readLetters(word: HTMLElement, { food: amount }: { food: number }) {
  const text = word.textContent!
  const canvas = document.createElement("canvas")
  const c = canvas.getContext("2d", { willReadFrequently: true })!
  const font = `700 ${READ}px ${getComputedStyle(word).fontFamily}`
  c.font = font
  const width = Math.ceil(c.measureText(text).width)
  const height = (ABOVE + BELOW) * READ
  canvas.width = width
  canvas.height = height
  c.font = font
  c.fillText(text, 0, ABOVE * READ)
  const { data } = c.getImageData(0, 0, width, height)
  const inside = (x: number, y: number) => data[(y * width + x) * 4 + 3] > 120

  const cells: number[] = []
  for (let i = 0; i < width * height; i++) if (data[i * 4 + 3] > 120) cells.push(i)
  const bits = Array.from(
    { length: Math.round(((cells.length / READ ** 2) * amount) / (900 * FOOD_SIZE ** 2)) },
    (): Bit => {
      const cell = cells[Math.floor(Math.random() * cells.length)]
      return {
        piece: anyPiece(0.08),
        x: (cell % width) / READ + random(-0.01, 0.01),
        y: Math.floor(cell / width) / READ - ABOVE,
        turn: random(0, 2 * Math.PI),
      }
    },
  )

  const bottoms = [...text].map((_, index): Bottom => {
    const from = Math.ceil(c.measureText(text.slice(0, index)).width)
    const to = Math.min(width, Math.floor(c.measureText(text.slice(0, index + 1)).width))
    const depths: number[] = []
    for (let x = from; x < to; x++) {
      let y = height - 1
      while (y > 0 && !inside(x, y)) y--
      depths.push(y)
    }
    const deepest = Math.max(...depths)
    const flat = (y: number) => y >= deepest - 1
    return {
      from: (from + depths.findIndex(flat)) / READ,
      to: (from + depths.findLastIndex(flat)) / READ,
      y: deepest / READ - ABOVE,
    }
  })
  free([c])
  return { bits, bottoms }
}

/** How large a piece of food is in a name of this size. */
export const foodSize = (fontSize: number) => fontSize * FOOD_SIZE

/** Canvas pixels per pixel of the page, for a canvas over {@link width} x {@link height}. */
export const sharpness = (width: number, height: number) =>
  Math.min(devicePixelRatio || 1, Math.max(1, Math.sqrt(MOST_PIXELS / (width * height))))

/** Gives {@link c} a new size, which also clears it. Its units are the page's pixels. */
export function resize(c: Canvas, width: number, height: number, dense: number) {
  c.canvas.width = Math.ceil(width * dense)
  c.canvas.height = Math.ceil(height * dense)
  c.scale(dense, dense)
}

/** Gives the memory back at once, instead of whenever the browser gets to it. */
export function free(layers: Canvas[]) {
  for (const { canvas } of layers) canvas.width = canvas.height = 0
}

/** Where the word is in {@link box}, both as the browser laid them out. */
export function measure(box: Element) {
  const { word, baseline } = wordIn(box)
  const at = box.getBoundingClientRect()
  const letters = word.getBoundingClientRect()
  const style = getComputedStyle(word)
  return {
    width: at.width,
    height: at.height,
    left: letters.left - at.left,
    line: baseline.getBoundingClientRect().bottom - at.top,
    wide: letters.width,
    size: parseFloat(style.fontSize),
    family: style.fontFamily,
  }
}
export type Place = ReturnType<typeof measure>

/**
 * A layer that holds only the word: {@link paint} draws into it in the page's pixels, from the
 * word's left edge and its line; {@link cut} leaves only what is inside the letters.
 */
export function wordLayer() {
  const [sauce, pile, letters, cut] = Array.from({ length: 4 }, () =>
    document.createElement("canvas").getContext("2d")!,
  )
  const layers = [sauce, pile, letters, cut]
  let size = 0
  let dense = 1
  /** What changed since the last cut, in canvas pixels. */
  let changed = { left: Infinity, top: Infinity, right: 0, bottom: 0 }

  const change = (x: number, y: number, radius: number) => {
    const [left, top] = [(x + BESIDE * size) * dense, (y + ABOVE * size) * dense]
    const far = radius * dense + 1
    changed = {
      left: Math.max(0, Math.min(changed.left, Math.floor(left - far))),
      top: Math.max(0, Math.min(changed.top, Math.floor(top - far))),
      right: Math.min(cut.canvas.width, Math.max(changed.right, Math.ceil(left + far))),
      bottom: Math.min(cut.canvas.height, Math.max(changed.bottom, Math.ceil(top + far))),
    }
  }

  return {
    /** Empties it for a word of another size. */
    fit(place: Place, sharp: number) {
      size = place.size
      dense = sharp
      for (const layer of layers) {
        resize(layer, place.wide + 2 * BESIDE * size, (ABOVE + BELOW) * size, dense)
        layer.translate(BESIDE * size, ABOVE * size)
      }
      letters.font = `700 ${size}px ${place.family}`
      letters.fillText("Dirty", 0, 0)
    },
    /** A piece of food with the sauce around it. */
    add(sheet: HTMLImageElement, { piece, x, y, turn }: Bit) {
      const scale = foodSize(size)
      const radius = 21 * scale + 4
      sauce.fillStyle = "#c4380f"
      sauce.beginPath()
      sauce.arc(x * size, y * size, radius, 0, 7)
      sauce.fill()
      drawPiece(pile, sheet, piece, { x: x * size, y: y * size, turn, size: scale })
      const reach = (Math.hypot(piece[2], piece[3]) / 2) * scale
      change(x * size, y * size, Math.max(radius, reach))
    },
    /** Takes away what is in this circle. */
    wipe(x: number, y: number, radius: number) {
      for (const layer of [sauce, pile]) {
        layer.save()
        layer.globalCompositeOperation = "destination-out"
        layer.beginPath()
        layer.arc(x, y, radius, 0, 7)
        layer.fill()
        layer.restore()
      }
      change(x, y, radius)
    },
    /** Draws the filled letters. Only what changed is cut out again. */
    draw(to: Canvas, { left, line }: Place) {
      const [x, y] = [changed.left, changed.top]
      const [width, height] = [changed.right - x, changed.bottom - y]
      if (width > 0 && height > 0) {
        cut.save()
        cut.setTransform(1, 0, 0, 1, 0, 0)
        cut.beginPath()
        cut.rect(x, y, width, height)
        cut.clip()
        cut.clearRect(x, y, width, height)
        for (const layer of [sauce, pile, letters]) {
          if (layer === letters) cut.globalCompositeOperation = "destination-in"
          cut.drawImage(layer.canvas, x, y, width, height, x, y, width, height)
        }
        cut.restore()
        changed = { left: Infinity, top: Infinity, right: 0, bottom: 0 }
      }
      to.drawImage(
        cut.canvas,
        left - BESIDE * size,
        line - ABOVE * size,
        cut.canvas.width / dense,
        cut.canvas.height / dense,
      )
    },
    free: () => free(layers),
  }
}

/**
 * Runs {@link frame} while {@link box} is on the screen and the tab is in front, with the seconds
 * it has run for and those since the last time.
 */
export function whileSeen(box: Element, frame: (time: number, passed: number) => void) {
  let request = 0
  let time = 0
  let last = 0
  const tick = (now: number) => {
    const passed = Math.min(0.05, Math.max(0, (now - last) / 1000))
    last = now
    time += passed
    request = requestAnimationFrame(tick)
    frame(time, passed)
  }
  const eye = new IntersectionObserver((entries) => {
    cancelAnimationFrame(request)
    if (!entries.at(-1)!.isIntersecting) return
    last = performance.now()
    request = requestAnimationFrame(tick)
  })
  eye.observe(box)
  return () => {
    eye.disconnect()
    cancelAnimationFrame(request)
  }
}
