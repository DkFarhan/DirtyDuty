import { createBars } from "./bars"
import { boardScene } from "./board"
import { chatScene } from "./chat"
import { claimsScene } from "./claims"
import { dishesScene } from "./dishes"
import { filmScene } from "./film"
import { clamp, lerp, smooth } from "./maths"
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
  const { G, byId, calm, scenes, measure, goTo } = stage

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
  const mark = byId("mark")
  const markD = byId("mD")
  const markArrow = byId("mA")
  const questions = byId("qs")
  const started = performance.now()
  let Y = window.scrollY
  let filmLoaded = false
  let frame = 0

  // Nothing below the first screen loads before the reader scrolls.
  const waiting = new Set([...scenes.map((scene) => scene.el), end])
  const loadPictures = () => {
    for (const section of waiting) {
      if (Y <= section.offsetTop - G.H * PICTURES_AHEAD) continue
      waiting.delete(section)
      section.classList.add("near")
      if (section.id === "wash") loadMess()
      for (const img of section.querySelectorAll<HTMLImageElement>("img[data-src]")) {
        img.src = img.dataset.src!
      }
    }
  }

  const loop = (now: number) => {
    const y = window.scrollY
    const step = Math.abs(y - Y)
    Y = calm.matches || step < 0.4 || step > G.H * 3 ? y : lerp(Y, y, 0.14)
    const T = calm.matches ? 0 : (now - started) / 1000

    scenes.forEach((scene, j) => {
      const at = (value: number) => ((value - scene.top) / G.H) * 100
      const s = at(Y)
      const r = Math.min(s, at(y))
      const length = scene.i + scene.c + scene.o
      const on =
        (j === 0 || r > 0) &&
        Math.max(0, at(y)) < length + 100 &&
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
      if (!filmLoaded && Y > scenes[1].top - G.H * FILM_AHEAD) {
        filmLoaded = true
        loadFilm()
      }
    }
    pitFrame()
    barsFrame()

    const box = mark.getBoundingClientRect()
    const t = calm.matches ? 1 : smooth((innerHeight - box.top) / box.height, 0.1, 0.8)
    if (box.top < innerHeight) {
      const left = 1 - t
      markD.setAttribute(
        "transform",
        `translate(${left * 120} ${left * 46}) rotate(${left * 24} 160 130)`,
      )
      markArrow.setAttribute(
        "transform",
        `translate(${-left * 110} ${left * 70}) rotate(${-left * 38} 130 140)`,
      )
    }
    header.classList.toggle("sc", y > G.H * 0.55)
    frame = requestAnimationFrame(loop)
  }

  const refit = () => {
    measure()
    relayOut()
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
  window.addEventListener("load", refit, { signal })
  // Texts are measured: once more with every font that arrives.
  document.fonts.addEventListener("loadingdone", refit, { signal })
  frame = requestAnimationFrame(loop)

  // Keyboard and screen-reader users go on from where the link took them.
  const focus = (el: HTMLElement) => {
    if (el.tabIndex < 0) el.tabIndex = -1
    el.focus({ preventScroll: true })
  }

  // Footer and menu links jump to the right moment of a section.
  root.addEventListener(
    "click",
    (event) => {
      const link = (event.target as Element).closest<HTMLAnchorElement>('a[href^="#"]')
      if (!link) return
      const id = link.getAttribute("href")!.slice(1)
      const scene = scenes.find((s) => s.el.id === id)
      if (scene?.i) {
        event.preventDefault()
        const y = goTo(id, +(link.dataset.q || 0.03))
        window.scrollTo(0, y)
        Y = y
        focus(scene.el)
      } else if (id === "qs") {
        event.preventDefault()
        let target: HTMLElement = questions
        if (link.dataset.open) {
          const question = questions.children[+link.dataset.open] as HTMLDetailsElement
          question.open = true
          target = question.querySelector("summary")!
        }
        window.scrollTo(0, questions.getBoundingClientRect().top + scrollY - innerHeight * 0.3)
        focus(target)
      }
    },
    { signal },
  )

  return () => {
    controller.abort()
    cancelAnimationFrame(frame)
  }
}
