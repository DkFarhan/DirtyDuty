import { MEDIA, REMINDER_STYLES, type Reminder } from "../content"
import { hex, smooth } from "./maths"
import { children, type Stage } from "./stage"

const PAPER = hex("#f6fffd")
const HOURS = ["6:00", "7:00", "8:30", "10:00"]

function element(tag: string, text: string) {
  const el = document.createElement(tag)
  el.textContent = text
  return el
}

/**
 * 5. The same phone turns into a lock screen. Scrolling brings the first reminders; choosing a
 * style sends its own. Returns what lays the cards out again after a resize.
 */
export function remindersScene({ G, byId, film, phone, byLayout, show, handover, signal }: Stage) {
  const picture = byId("rph")
  const stack = byId("stack")
  const clock = byId("clk")
  const tones = byId("tones")
  // As high as what Safari's bottom bar covers now: the buttons stand that much higher.
  const bar = byId("bv")
  let covered = 0
  const buttons = children(tones)
  const walls = children(byId("walls"))
  const backdrop = byId("rbg")
  const dark = byId("blk")
  const text = byId("rt")
  const linesOf = (name: string) => REMINDER_STYLES.find((style) => style.name === name)!.lines
  const [funny] = REMINDER_STYLES
  let current = funny.name
  let next = 0
  /** The reader is sending reminders: scrolling leaves them alone until the scene is left. */
  let byHand = false
  let step = -1
  let cards: HTMLElement[] = []
  stack.textContent = ""
  handover.lastCard = () => cards.at(-1)?.getBoundingClientRect() ?? null

  const layOut = () => {
    let y = stack.clientHeight
    let tucked = 0
    for (let depth = 0; depth < cards.length; depth++) {
      const card = cards[cards.length - 1 - depth]
      const h = card.offsetHeight
      const tuck = depth > 2 || (depth > 0 && (tucked > 0 || y - h - 8 < 0))
      if (tuck && !tucked) tucked = depth
      card.classList.toggle("tuck", tuck)
      let top: number
      if (!tuck) {
        y -= h + (depth ? 8 : 0)
        top = y
      } else top = y - 10 * (depth - tucked + 1)
      const behind = tuck ? depth - tucked + 1 : 0
      card.style.zIndex = String(50 - depth)
      card.style.opacity = String([1, 0.7, 0.35][behind] || 0)
      card.style.transformOrigin = "50% 0"
      card.style.transform = `translateY(${top}px) scale(${1 - 0.055 * behind})`
      card.querySelector("i")!.textContent = depth
        ? (byHand ? depth * 2 + " min" : ["1h", "3h", "4h"][Math.min(depth - 1, 2)]) + " ago"
        : "now"
    }
  }
  const add = ([title, line]: Reminder) => {
    const card = document.createElement("div")
    card.className = "nt"
    const icon = document.createElement("img")
    icon.src = `${MEDIA}/appicon.png`
    icon.alt = ""
    card.append(icon, element("b", title), element("i", "now"), element("span", line))
    card.style.opacity = "0"
    card.style.transform = `translateY(${stack.clientHeight + 30}px) scale(.9)`
    stack.append(card)
    // Read back, so the card starts its transition from below the screen.
    void card.offsetHeight
    cards.push(card)
    while (cards.length > 6) cards.shift()!.remove()
    layOut()
  }
  const pick = (name: string) => {
    current = name
    REMINDER_STYLES.forEach((style, i) => {
      buttons[i].setAttribute("aria-pressed", String(style.name === name))
      walls[i].classList.toggle("on", style.name === name)
    })
  }
  const clear = () => {
    cards = []
    stack.textContent = ""
  }
  const send = () => {
    const lines = linesOf(current)
    add(lines[next++ % lines.length])
  }

  tones.addEventListener(
    "click",
    (event) => {
      const button = (event.target as Element).closest("button")
      if (!button) return
      const same = byHand && button.textContent === current
      byHand = true
      if (!same) {
        clear()
        pick(button.textContent)
        next = 0
        clock.textContent = "7:00"
      }
      send()
    },
    { signal },
  )
  byId("more").addEventListener(
    "click",
    () => {
      if (!byHand) {
        byHand = true
        next = cards.length
      }
      send()
    },
    { signal },
  )
  signal.addEventListener("abort", clear)

  const scene = film("remind", (p, e, x) => {
    phone(picture)
    const paper = smooth(e, 0, 0.55)
    backdrop.style.opacity = String(paper)
    scene.covers = [{ color: PAPER, top: paper, bottom: paper }]
    if (bar.offsetHeight !== covered) relayOut()
    picture.style.opacity = String(smooth(e, 0.22, 0.42))
    dark.style.opacity = String(1 - smooth(e, 0.5, 0.8))
    const t = smooth(e, 0.5, 0.95)
    show(text, t * (1 - smooth(x, 0.25, 0.6)), `translateY(${(1 - t) * 26}px)`)
    // While the buttons are fully shown, the phone ends behind them: nothing below them can peek
    // out. Measured on screen, as they glide when Safari's bar changes.
    const top = () => tones.getBoundingClientRect().top - scene.stage.getBoundingClientRect().top
    const cut = G.m && t >= 1 && x <= 0.25 ? 862 - (top() + 28 - G.py) / G.s : 0
    picture.style.clipPath = cut > 0 ? `inset(-200px -200px ${cut}px -200px)` : "none"
    if (byHand) return
    const wanted = e < 0.8 ? -1 : p < 0.27 ? 0 : p < 0.52 ? 1 : p < 0.77 ? 2 : 3
    if (wanted === step) return
    while (cards.length > wanted + 1) cards.pop()!.remove()
    while (cards.length < wanted + 1) add(funny.lines[cards.length])
    step = wanted
    clock.textContent = HOURS[Math.max(0, wanted)]
    layOut()
  })
  scene.leave = () => {
    if (!byHand) return
    byHand = false
    step = -1
    clear()
    pick(funny.name)
  }

  function relayOut() {
    covered = bar.offsetHeight
    // On phones the newest card sits just above where the buttons come to rest.
    // On a phone on its side it sits just above the screen's lower edge, or the phone picture's
    // when all of that is in view (a small, nearly square window).
    const bottom = byLayout(
      Math.max(84, 865 - (G.H - G.py) / G.s),
      Math.max(84, 844 - (tones.offsetTop - covered - 10 - G.py) / G.s + 12),
      84,
    )
    stack.style.bottom = bottom + "px"
    layOut()
  }
  return relayOut
}
