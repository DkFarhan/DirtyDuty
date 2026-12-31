import { footerLogo } from "@/components/site-footer/logo-motion"
import { createBars } from "./bars"
import { boardScene } from "./board"
import { chatScene } from "./chat"
import { claimsScene } from "./claims"
import { dishesScene } from "./dishes"
import { filmScene } from "./film"
import { clamp, lerp } from "./maths"
import { createPit } from "./pit"
import { rankingScene } from "./ranking"
import { remindersScene } from "./reminders"
import { createStage } from "./stage"
import { streaksScene } from "./streaks"
import { turnsScene } from "./turns"

/** How far ahead of a section, in screens, its pictures start loading. */
const PICTURES_AHEAD = 2
const FILM_AHEAD = 1.5

/**
 * The landing page's scroll engine: one loop that draws every scene from the scroll position alone,
 * so the page looks the same at a given place however the reader got there. {@link root} is the
 * element the page's styles are scoped to. Returns what stops it and undoes what it added.
 */
export function startLanding(root: HTMLElement) {
  const controller = new AbortController()
  const { signal } = controller
  const stage = createStage(root, signal)
  const { G, byId, calm, scenes, measure, follow, goTo } = stage

  chatScene(stage)
  const loadFilm = filmScene(stage)
  turnsScene(stage)
  boardScene(stage)
  const relayOut = remindersScene(stage)
  const loadMess = dishesScene(stage)
  streaksScene(stage)
  rankingScene(stage)
  claimsScene(stage)
  const pitFrame = createPit(stage)
  const barsFrame = createBars(stage)

  const header = byId("hdr")
  const end = byId("end")
  const footer = end.querySelector("footer")!
  const drawLogo = footerLogo()
  const questions = byId("qs")
  const page = document.documentElement
  const started = performance.now()
  let Y = window.scrollY
  let filmLoaded = false
  let frame = 0
  /** What the page is laid out for: its width, where the end starts, and the last scroll position. */
  let width = 0
  let endTop = 0
  let lastY = 0

  // Nothing below the first screen loads before the reader scrolls.
  const waiting = new Set([...scenes.map((scene) => scene.el), end])
  const loadPictures = () => {
    for (const section of waiting) {
      if (Y <= section.offsetTop - G.U * PICTURES_AHEAD) continue
      waiting.delete(section)
      section.classList.add("near")
      if (section.id === "wash") loadMess()
      for (const img of section.querySelectorAll<HTMLImageElement>("img[data-src]")) {
        img.src = img.dataset.src!
      }
    }
  }

  const loop = (now: number) => {
    // The phone is being turned: the browser may already have moved the page, so wait for "resize".
    // Not `innerWidth`: on iPhones that also changes with pinch-zoom, which sends no "resize".
    if ((G.m || G.f) && page.clientWidth !== width) {
      frame = requestAnimationFrame(loop)
      return
    }
    if (follow()) relayOut()
    const y = window.scrollY
    const step = Math.abs(y - Y)
    Y = calm.matches || step < 0.4 || step > G.U * 3 ? y : lerp(Y, y, 0.14)
    const T = calm.matches ? 0 : (now - started) / 1000

    // How long a stage is still seen after its scene, in hundredths of a screen of scrolling. On a
    // phone the stage also fills the room of the browser's bars, and the end uncovers the last one.
    const leaving = (G.V / G.U) * 100
    scenes.forEach((scene, j) => {
      const at = (value: number) => ((value - scene.top) / G.U) * 100
      const s = at(Y)
      const r = Math.min(s, at(y))
      const length = scene.i + scene.c + scene.o
      const on =
        (j === 0 || r > 0) &&
        Math.max(0, at(y)) < length + leaving &&
        !(scene.el.id === "take" && s >= length)
      if (on !== scene.on) {
        scene.on = on
        scene.stage.classList.toggle("off", !on)
        if (!on) scene.leave?.()
      }
      if (on || scene.stale) {
        scene.stale = false
        scene.draw(
          clamp((s - scene.i) / scene.c),
          scene.i ? clamp(s / scene.i) : 1,
          scene.o ? clamp((s - scene.i - scene.c) / scene.o) : 0,
          T,
        )
      }
    })

    if (y > 0) {
      if (waiting.size) loadPictures()
      if (!filmLoaded && Y > scenes[1].top - G.U * FILM_AHEAD) {
        filmLoaded = true
        loadFilm()
      }
    }
    pitFrame()
    barsFrame()

    drawLogo(calm.matches)
    header.classList.toggle("sc", y > G.U * 0.55)
    header.classList.toggle("ov", footer.getBoundingClientRect().top < header.offsetHeight)
    frame = requestAnimationFrame(loop)
  }

  /** Where the reader is, kept across a new layout: returns the scroll position of the same moment. */
  const keepPlace = () => {
    if (Y >= endTop) {
      const share = (Y - endTop) / Math.max(1, lastY - endTop)
      return () => endTop + share * (lastY - endTop)
    }
    const scene = scenes.findLast(({ top }) => top <= Y) ?? scenes[0]
    const { i, c } = scene
    const s = ((Y - scene.top) / G.U) * 100
    return () => {
      // The way through a scene can be longer in one layout than in the other (the Board).
      const through = clamp((s - i) / c) * (scene.c - c)
      return scene.top + ((s + through) * G.U) / 100
    }
  }
  const refit = () => {
    const { m, f } = G
    const samePlace = width ? keepPlace() : null
    width = page.clientWidth
    measure()
    relayOut()
    endTop = end.offsetTop
    lastY = page.scrollHeight - innerHeight
    if (!samePlace || (G.m === m && G.f === f)) return
    // The phone was turned: the scenes are as long as the screen is high, so stay at the same one.
    // Done here, as a font that arrives during the turn can lay the page out before "resize" does.
    const y = samePlace()
    window.scrollTo(0, y)
    Y = y
  }
  refit()
  window.addEventListener(
    "resize",
    () => {
      refit()
      if (filmLoaded) loadFilm()
    },
    { signal },
  )
  // An opened answer makes the page longer ("toggle" doesn't bubble).
  questions.addEventListener("toggle", () => (lastY = page.scrollHeight - innerHeight), {
    capture: true,
    signal,
  })
  // Keyboard and screen-reader users go on from where the link took them.
  const focus = (el: HTMLElement) => {
    if (el.tabIndex < 0) el.tabIndex = -1
    el.focus({ preventScroll: true })
  }

  /** Goes to the right moment of a section, as its footer link says. False if there is none. */
  const jump = (id: string, { q, open }: DOMStringMap = {}) => {
    const scene = scenes.find((s) => s.el.id === id)
    if (scene?.i) {
      const y = goTo(id, +(q || 0.03))
      window.scrollTo(0, y)
      Y = y
      focus(scene.el)
    } else if (id === "qs") {
      let target: HTMLElement = questions
      if (open) {
        const question = questions.children[+open] as HTMLDetailsElement
        question.open = true
        target = question.querySelector("summary")!
      }
      window.scrollTo(0, questions.getBoundingClientRect().top + scrollY - innerHeight * 0.3)
      focus(target)
    } else return false
    return true
  }
  root.addEventListener(
    "click",
    (event) => {
      const link = (event.target as Element).closest<HTMLAnchorElement>('a[href^="#"]')
      if (link && jump(link.hash.slice(1), link.dataset)) event.preventDefault()
    },
    { signal },
  )

  // Opened at a link's address from another page (/#board): to the same moment. Back and a reload
  // return to where the reader was, which the browser does itself.
  const [visit] = performance.getEntriesByType("navigation") as PerformanceNavigationTiming[]
  // "Questions" comes after the other link to them.
  const asked = [...root.querySelectorAll<HTMLAnchorElement>('footer a[href^="#"]')].findLast(
    (link) => link.hash === location.hash,
  )
  let arrived: number | null = null
  const arrive = () => {
    if (!asked) return
    jump(asked.hash.slice(1), asked.dataset)
    arrived = window.scrollY
  }
  // Until the reader moves: the browser goes to the start of the section, and fonts move the end.
  const stay = () => {
    refit()
    if (arrived !== null) arrive()
  }
  if (visit?.type === "navigate") arrive()
  for (const type of ["wheel", "touchstart", "pointerdown", "keydown"]) {
    window.addEventListener(type, () => (arrived = null), { passive: true, signal })
  }
  window.addEventListener("load", stay, { signal })
  // Texts are measured: once more with every font that arrives.
  document.fonts.addEventListener("loadingdone", stay, { signal })
  frame = requestAnimationFrame(loop)

  return () => {
    controller.abort()
    cancelAnimationFrame(frame)
  }
}
