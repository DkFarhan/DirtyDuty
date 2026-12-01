/**
 * The colour iOS Safari paints behind the status bar while a full-screen Progress overlay is open.
 *
 * Safari tints the top edge from the top-most fixed element's solid background colour, falling
 * back to the theme-color meta and the html/body canvas. The overlays paint gradients (or a
 * translucent scrim), which Safari can't sample, so it kept whatever it had last (the light
 * launch splash). While an overlay is open we point all three at its top colour, for the app's
 * current theme, and put them back when the last overlay closes.
 */
export type StatusBarTint = { dark: string; light: string }

type Entry = { tint: StatusBarTint }

const stack: Entry[] = []
let saved: {
  metas: { meta: HTMLMetaElement; content: string }[]
  html: string
  body: string
} | null = null
let observer: MutationObserver | null = null

function isDark() {
  return document.documentElement.classList.contains("dark")
}

function metas() {
  return Array.from(document.querySelectorAll<HTMLMetaElement>('meta[name="theme-color"]'))
}

function apply() {
  const top = stack[stack.length - 1]
  if (!top) return
  const color = isDark() ? top.tint.dark : top.tint.light
  metas().forEach((meta) => {
    if (meta.content !== color) meta.content = color
  })
  document.documentElement.style.backgroundColor = color
  document.body.style.backgroundColor = color
}

function restore() {
  if (!saved) return
  // The theme may have changed while the overlay was open: the theme provider then rewrote the
  // metas, which apply() overwrote again, so put back the canvas for the theme in force now.
  const canvas = isDark() ? "#061923" : "#edf8f4"
  saved.metas.forEach(({ meta }) => {
    meta.content = canvas
  })
  document.documentElement.style.backgroundColor = saved.html
  document.body.style.backgroundColor = saved.body
  saved = null
}

/** Pushes a tint; returns the function that removes it again. */
export function pushStatusBarTint(tint: StatusBarTint): () => void {
  if (typeof document === "undefined") return () => {}
  const entry: Entry = { tint }
  if (stack.length === 0) {
    saved = {
      metas: metas().map((meta) => ({ meta, content: meta.content })),
      html: document.documentElement.style.backgroundColor,
      body: document.body.style.backgroundColor,
    }
    // Follow a theme switch (it toggles html.dark and rewrites the metas) while open.
    if (typeof MutationObserver === "function") {
      observer = new MutationObserver(apply)
      observer.observe(document.documentElement, { attributes: true, attributeFilter: ["class"] })
      metas().forEach((meta) =>
        observer?.observe(meta, { attributes: true, attributeFilter: ["content"] }),
      )
    }
  }
  stack.push(entry)
  apply()
  return () => {
    const index = stack.indexOf(entry)
    if (index === -1) return
    stack.splice(index, 1)
    if (stack.length > 0) {
      apply()
      return
    }
    observer?.disconnect()
    observer = null
    restore()
  }
}

/** Top colours of the overlays (dark, light). */
export const OVERLAY_TINTS = {
  /** The canvas: unlock screens paint it solid. */
  canvas: { dark: "#061923", light: "#edf8f4" },
  /** Welcome and recap stories: the top of their gradient. */
  stories: { dark: "#0a2c35", light: "#f3fbf8" },
  /** Level/rank cards: the 62% dim over the canvas. */
  card: { dark: "#040f15", light: "#edf8f4" },
  /** Housemate and sticker sheets: the 55% scrim over the canvas. */
  sheet: { dark: "#04131a", light: "#e7f4f0" },
} satisfies Record<string, StatusBarTint>
