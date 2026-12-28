import { NOTES } from "../content"
import { back, clamp, hex, lerp, smooth } from "./maths"
import { children, type Stage } from "./stage"

/** The wall's gradient where a phone's screen begins and ends. */
const WALL = [
  { color: hex("#fafcfb"), top: 1, bottom: 0 },
  { color: hex("#f3f7f6"), top: 0, bottom: 1 },
]

/** 4. The sticky notes fly into the app's Board. */
export function boardScene({ G, byId, film, phone, byLayout, show, spot }: Stage) {
  const picture = byId("bph")
  const find = (selector: string) => picture.querySelector<HTMLElement>(selector)!
  const notes = children(byId("notes"))
  const list = find(".mv")
  const slots = [...picture.querySelectorAll<HTMLElement>(".slot")]
  const headings = [...picture.querySelectorAll<HTMLElement>(".sh")]
  const toBuy = find("[data-buy]")
  const toBuyTab = find("[data-buy2]")
  const listsTab = toBuyTab.parentElement as HTMLElement
  const forYou = find("[data-new]")
  const events = find("[data-ev]")
  const seenBy = find("[data-seen]")
  const seenSam = find("[data-s]")
  const seenLeo = find("[data-l]")
  const shoppingCount = find(".cnt>div+div")
  const first = byId("b1")
  const second = byId("b2")
  const readers = byId("who3")
  const tilt = (i: number) => (G.m || G.f ? [-3, 5, -7][i] : NOTES[i].tilt)
  const offset = (el: HTMLElement) => {
    let y = 0
    let at: HTMLElement | null = el
    while (at && at !== list) {
      y += at.offsetTop
      at = at.offsetParent as HTMLElement | null
    }
    return y
  }

  const scene = film("board", (p, e, x) => {
    const { H, s, px, py, f } = G
    const m = G.m || f
    phone(picture)
    const y1 = offset(slots[0]) - byLayout(140, 172, 330)
    const y2 = offset(slots[1]) - byLayout(180, 250, 400)
    const y3 = offset(slots[0]) - byLayout(112, clamp((H - 140 - py) / s - 175, 90, 190), 290)
    const at = byLayout(
      [0.37, 0.47, 0.57, 0.67, 0.73, 0.82],
      [0.3, 0.4, 0.5, 0.62, 0.72, 0.82],
      [0.2, 0.34, 0.44, 0.56, 0.68, 0.8],
    )
    const scrolled = Math.max(
      0,
      lerp(
        lerp(lerp(0, y1, smooth(p, at[0], at[1])), y2, smooth(p, at[2], at[3])),
        y3,
        smooth(p, at[4], at[5]),
      ),
    )
    list.style.transform = `translateY(${-scrolled}px)`
    picture.style.setProperty("--sbo", String(clamp(scrolled / 24)))

    const bt = m ? 0.235 : 0.17
    const buy = String(Math.round(smooth(p, bt, bt + 0.07) * 3))
    const glow = m ? smooth(p, 0.225, 0.27) * (1 - smooth(p, 0.33, 0.4)) : 0
    listsTab.style.background = glow > 0.01 ? `rgba(118,233,222,${glow * 0.32})` : ""
    listsTab.style.boxShadow = glow > 0.01 ? `inset 0 0 0 1.5px rgba(118,233,222,${glow})` : ""
    listsTab.style.borderRadius = m ? "18px" : ""
    listsTab.style.color = glow > 0.3 ? "#fff" : ""
    toBuy.textContent = buy
    toBuyTab.textContent = buy
    toBuyTab.style.display = buy !== "0" ? "" : "none"
    toBuy.style.transform = `scale(${1 + Math.sin(clamp((p - bt) / 0.08) * Math.PI) * 0.4})`
    toBuy.style.display = "inline-block"
    forYou.textContent = p > (m ? 0.68 : 0.62) ? "1" : "0"
    events.textContent = p > (m ? 0.5 : 0.4) ? "1 event" : " "
    const seen = p > (m ? 0.94 : 0.9) ? 3 : p > (m ? 0.885 : 0.82) ? 2 : 1
    seenBy.textContent = `Seen by ${seen} of 3`
    seenSam.style.opacity = seen > 1 ? "1" : ".45"
    seenLeo.style.opacity = seen > 2 ? "1" : ".45"

    notes.forEach((note, i) => {
      const [tx, ty, k] = spot(i)
      const a = (m ? [0.11, 0.36, 0.56] : [0.04, 0.24, 0.46])[i]
      const q = smooth(p, a, a + (m ? 0.15 : 0.17))
      const inn =
        i === 2
          ? x > 0 || e >= 0.95
            ? 1
            : 0
          : m
            ? back(clamp((p - (i ? 0 : 0.035)) / 0.045))
            : back(clamp((e - 0.6 - i * 0.08) / 0.25))
      const target =
        i === 0 ? (m ? listsTab : shoppingCount) : (slots[i - 1].firstElementChild as HTMLElement)
      const targetY = offset(target) - scrolled
      const cx = px + (9 + (i === 0 ? (m ? 288 : 290) : 195)) * s
      const cy = py + (9 + targetY + target.offsetHeight / 2) * s
      const lift = Math.sin(q * Math.PI)
      const end = i === 0 ? 0.18 : (target.offsetHeight * s) / 196
      show(
        note,
        clamp(inn * 2) * (1 - smooth(q, 0.82, 1)),
        `translate3d(${lerp(tx, cx - 98, q) - (98 - 98 * k) * (1 - q)}px,${lerp(ty, cy - 98, q) - (98 - 98 * k) * (1 - q) - lift * H * (f ? 0.02 : 0.09) + (1 - inn) * -60}px,0) rotate(${tilt(i) * (1 - q) + lift * (i % 2 ? -13 : 13)}deg) scale(${lerp(k, i === 0 ? 0.18 : end * 1.7, q)},${lerp(k, end, q)})`,
      )
      const g = clamp((p - a + 0.02) / 0.09)
      const magnet = note.firstElementChild as HTMLElement
      magnet.style.transform = `translateY(${g * g * 260}px) rotate(${g * 160}deg)`
      magnet.style.opacity = String(1 - smooth(g, 0.5, 1))
      if (i) {
        const o = smooth(q, 0.78, 1)
        const makeRoom = m && i === 2 ? 1 - smooth(p, 0.775, 0.82) : 1
        target.style.opacity = String(o * makeRoom)
        target.style.transform = `scale(${lerp(0.92, 1, back(o))})`
        headings[i - 1].style.opacity = String(o * makeRoom)
      }
    })
    if (m) notes.forEach((note, i) => (note.style.zIndex = String([14, 13, 12][i])))

    const v = m ? smooth(p, 0.71, 0.755) : smooth(p, 0.66, 0.71)
    const w = m ? smooth(p, 0.755, 0.81) : smooth(p, 0.71, 0.77)
    const out = 1 - smooth(x, 0.1, 0.45)
    show(first, smooth(e, 0.3, 0.7) * (1 - v), `translateY(${-v * 26}px)`)
    show(second, w * out, `translateY(${(1 - w) * 26}px)`)
    readers.style.transform = `translateY(${byLayout(H - readers.offsetHeight - 14, H - readers.offsetHeight - 18, G.wy)}px)`
    show(readers, out)
    children(readers).forEach((row, i) => {
      const o = back(clamp((p - (m ? [0.8, 0.865, 0.925] : [0.74, 0.81, 0.89])[i]) / 0.05))
      row.style.opacity = String(clamp(o * 1.5))
      row.style.transform = m ? `translateY(${(1 - o) * 46}px)` : `translateX(${(1 - o) * -30}px)`
      ;(row.firstElementChild as HTMLElement).style.transform = `scale(${o})`
    })
  })
  scene.covers = WALL
}
