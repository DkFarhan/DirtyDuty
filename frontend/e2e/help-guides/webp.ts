import { existsSync, readFileSync, writeFileSync } from "node:fs"
import type { Browser, Page } from "@playwright/test"

/** Chromium does the webp work, so the pictures need no image package. */
const QUALITY = 0.82
/** Two runs differ a little in how gradients and blurs are dithered; that is not a change. */
const NOTICEABLE = 40
const PIXELS = 12
/** A small shift of a whole area is one, though: the average difference per colour value. */
const AVERAGE = 0.5

const pages = new WeakMap<Browser, Promise<Page>>()

function workbench(browser: Browser) {
  let page = pages.get(browser)
  if (!page) {
    page = browser.newContext().then((context) => context.newPage())
    pages.set(browser, page)
  }
  return page
}

/** An iPhone's status bar, in CSS pixels. */
export const STATUS_BAR = 59

/**
 * The screenshot as webp, with the status bar of the iPhone in public/help/ios-safari.webp drawn
 * on top: dark on a light screen, light on a dark one. A page that starts below the bar gets the
 * bar's room first, in the colour of its top edge; what is `scrolled` up behind the bar fades out.
 */
export async function toWebp(browser: Browser, png: Buffer, scrolled = false): Promise<Buffer> {
  const page = await workbench(browser)
  const data = await page.evaluate(
    async ({ source, quality, bar, scrolled }) => {
      const image = new Image()
      image.src = source
      await image.decode()
      const { naturalWidth: width, naturalHeight: height } = image
      const room = height < 1704 ? bar * 2 : 0
      const canvas = document.createElement("canvas")
      canvas.width = width
      canvas.height = height + room
      const c = canvas.getContext("2d", { willReadFrequently: true })!
      // Something may be cut off at the top edge then: only its corner is sure to be background.
      if (room) c.drawImage(image, scrolled ? 2 : 0, 0, scrolled ? 1 : width, 1, 0, 0, width, room)
      c.drawImage(image, 0, room)
      if (scrolled && !room) {
        // The page's own background, taken from its left edge, over the bar and a little further.
        const cover = document.createElement("canvas")
        cover.width = width
        cover.height = bar * 2 + 24
        const over = cover.getContext("2d")!
        over.drawImage(image, 2, 0, 1, cover.height, 0, 0, width, cover.height)
        const fade = over.createLinearGradient(0, bar * 2 - 12, 0, cover.height)
        fade.addColorStop(0, "#000")
        fade.addColorStop(1, "transparent")
        over.globalCompositeOperation = "destination-in"
        over.fillStyle = fade
        over.fillRect(0, 0, width, cover.height)
        c.drawImage(cover, 0, 0)
      }

      const [r, g, b] = c.getImageData(width / 2, 6, 1, 1).data
      const ink = 0.299 * r + 0.587 * g + 0.114 * b < 120 ? "255,255,255" : "10,14,12"
      const box = (x1: number, y1: number, x2: number, y2: number, radius: number) => {
        c.beginPath()
        c.roundRect(x1, y1, x2 - x1, y2 - y1, radius)
      }
      c.fillStyle = "#000"
      box(268, 24, 518, 98, 37)
      c.fill()
      c.fillStyle = `rgb(${ink})`
      c.font = "600 34px -apple-system, 'SF Pro Text', Inter, Helvetica, sans-serif"
      c.textAlign = "center"
      c.textBaseline = "alphabetic"
      c.fillText("9:41", 112, 74)
      for (let n = 0; n < 4; n++) {
        box(582 + n * 11, 62 - n * 5, 589 + n * 11, 72, 2)
        c.fill()
      }
      const from = (225 * Math.PI) / 180
      const to = (315 * Math.PI) / 180
      c.strokeStyle = `rgb(${ink})`
      c.lineWidth = 5
      for (const radius of [19.5, 12]) {
        c.beginPath()
        c.arc(652, 74, radius, from, to)
        c.stroke()
      }
      c.beginPath()
      c.moveTo(652, 74)
      c.arc(652, 74, 7.5, from, to)
      c.fill()
      box(688, 53, 728, 69, 4)
      c.fill()
      c.fillStyle = c.strokeStyle = `rgba(${ink},0.55)`
      c.lineWidth = 2
      box(685, 50, 731, 72, 6)
      c.stroke()
      box(734, 57, 737, 65, 1)
      c.fill()
      return canvas.toDataURL("image/webp", quality)
    },
    {
      source: `data:image/png;base64,${png.toString("base64")}`,
      quality: QUALITY,
      bar: STATUS_BAR,
      scrolled,
    },
  )
  return Buffer.from(data.split(",")[1], "base64")
}

/** Writes the picture unless the one already there looks the same. */
export async function writeIfChanged(browser: Browser, file: string, webp: Buffer) {
  if (existsSync(file)) {
    const before = readFileSync(file)
    if (before.equals(webp)) return false
    const page = await workbench(browser)
    const same = await page.evaluate(
      async ({ sources, noticeable, limit, average }) => {
        const [a, b] = await Promise.all(
          sources.map(async (source) => {
            const image = new Image()
            image.src = source
            await image.decode()
            const canvas = document.createElement("canvas")
            canvas.width = image.naturalWidth
            canvas.height = image.naturalHeight
            const context = canvas.getContext("2d")!
            context.drawImage(image, 0, 0)
            return context.getImageData(0, 0, canvas.width, canvas.height)
          }),
        )
        if (a.width !== b.width || a.height !== b.height) return false
        let changed = 0
        let total = 0
        for (let i = 0; i < a.data.length; i += 4) {
          const red = Math.abs(a.data[i] - b.data[i])
          const green = Math.abs(a.data[i + 1] - b.data[i + 1])
          const blue = Math.abs(a.data[i + 2] - b.data[i + 2])
          total += red + green + blue
          if (Math.max(red, green, blue) > noticeable && ++changed > limit) return false
        }
        return total / (a.width * a.height * 3) <= average
      },
      {
        sources: [before, webp].map((data) => `data:image/webp;base64,${data.toString("base64")}`),
        noticeable: NOTICEABLE,
        limit: PIXELS,
        average: AVERAGE,
      },
    )
    if (same) return false
  }
  writeFileSync(file, webp)
  return true
}
