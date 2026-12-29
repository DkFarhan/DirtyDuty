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

export async function toWebp(browser: Browser, png: Buffer): Promise<Buffer> {
  const page = await workbench(browser)
  const data = await page.evaluate(
    async ({ source, quality }) => {
      const image = new Image()
      image.src = source
      await image.decode()
      const canvas = document.createElement("canvas")
      canvas.width = image.naturalWidth
      canvas.height = image.naturalHeight
      canvas.getContext("2d")!.drawImage(image, 0, 0)
      return canvas.toDataURL("image/webp", quality)
    },
    { source: `data:image/png;base64,${png.toString("base64")}`, quality: QUALITY },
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
