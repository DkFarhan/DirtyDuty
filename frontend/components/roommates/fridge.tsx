"use client"
/* eslint-disable @next/next/no-html-link-for-pages -- normal page loads on purpose: the app has a root layout of its own */
/* eslint-disable @next/next/no-img-element -- images are unoptimized here, and these are webp */
import { useEffect, useRef, useState, type CSSProperties, type ReactNode } from "react"
import { MEDIA } from "@/components/landing/v8/content"
import { HEADLINE, HEADLINE_DONE, NOTES, type FridgeNote } from "./content"
import styles from "./roommates.module.css"

/** A swipe or drag shorter than this, in pixels, is a tap. */
const TAP = 6
/** "Throw them all" throws one note after another, this many milliseconds apart. */
const NEXT_AFTER_MS = 240

const place = ({ color, wide, phone, tilt }: FridgeNote) =>
  ({
    "--c": color,
    "--x": `${wide[0]}%`,
    "--y": `${wide[1]}%`,
    "--mx": `${phone[0]}%`,
    "--my": `${phone[1]}%`,
    "--r": `${tilt}deg`,
  }) as CSSProperties

/** A note's way off the door: speed in pixels per 60th of a second, and place in pixels. */
type Throw = { vx: number; vy: number; x: number; y: number }

/**
 * The first screen: the headline, the words under it ({@link children}) and the fridge. Its notes
 * come off by dragging, swiping, tapping or the keyboard, and each becomes a reminder on the phone.
 */
export function Fridge({ children }: { children: ReactNode }) {
  /** The notes that are off, in the order they came off. */
  const [off, setOff] = useState<number[]>([])
  const notes = useRef<(HTMLButtonElement | null)[]>([])
  const clear = useRef<HTMLButtonElement>(null)
  /** The same notes, known at once; and what still runs: each flying note, the throws to come. */
  const gone = useRef(new Set<number>())
  const frames = useRef(new Map<number, number>())
  const timers = useRef<number[]>([])
  const done = off.length === NOTES.length

  const still = () => {
    frames.current.forEach((frame) => cancelAnimationFrame(frame))
    frames.current.clear()
    timers.current.forEach((timer) => window.clearTimeout(timer))
    timers.current = []
  }
  useEffect(() => still, [])

  const throwNote = (index: number, { vx, vy, x, y }: Throw) => {
    const note = notes.current[index]
    if (!note || gone.current.has(index)) return
    gone.current.add(index)
    setOff((before) => [...before, index])
    if (document.activeElement === note) {
      // On to the next note, and from the last one to "Put them back". No jump after a tap.
      const next = NOTES.findIndex((_, i) => !gone.current.has(i))
      const target = notes.current[next] ?? clear.current
      target?.focus({ preventScroll: !note.matches(":focus-visible") })
    }
    // While it falls, too: focus on it would be lost when it is gone.
    note.inert = true
    if (matchMedia("(prefers-reduced-motion: reduce)").matches) {
      note.hidden = true
      return
    }
    let turn = 0
    let last = 0
    const fly = (now: number) => {
      // As fast on every screen: counted in frames of a 60th of a second.
      const passed = last ? Math.min(3, (now - last) / (1000 / 60)) : 1
      last = now
      vy += 0.9 * passed
      x += vx * passed
      y += vy * passed
      turn += vx * 0.5 * passed
      note.style.transform = `translate(${x}px,${y}px) rotate(${turn}deg)`
      if (y < innerHeight + 300) frames.current.set(index, requestAnimationFrame(fly))
      else note.hidden = true
    }
    frames.current.set(index, requestAnimationFrame(fly))
  }

  const throwAll = () => {
    const rest = NOTES.map((_, index) => index).filter((index) => !gone.current.has(index))
    timers.current.push(
      ...rest.map((index, k) =>
        window.setTimeout(
          () => throwNote(index, { vx: k % 2 ? 5 : -5, vy: -8, x: 0, y: 0 }),
          k * NEXT_AFTER_MS,
        ),
      ),
    )
  }

  const putBack = () => {
    still()
    gone.current.clear()
    setOff([])
    for (const note of notes.current) {
      if (!note) continue
      note.hidden = false
      note.inert = false
      note.style.transform = ""
    }
  }

  return (
    <section className={styles.kitchen}>
      <i aria-hidden="true" className={styles.ground} />
      <i aria-hidden="true" className={styles.grain} />
      <div className={`${styles.wrap} ${styles.first}`}>
        <div className={styles.say}>
          <h1>{done ? HEADLINE_DONE : HEADLINE}</h1>
          {children}
        </div>
        <div className={styles.fridge}>
          <i aria-hidden="true" className={styles.foot} />
          <i aria-hidden="true" className={`${styles.foot} ${styles.right}`} />
          <i aria-hidden="true" className={styles.handle} />
          <div className={styles.door}>
            <div className={styles.lock}>
              <div>
                <time>7:00</time>
                <small>Friday</small>
                {/* All in the page from the start; the newest shows on top. */}
                <div aria-live="polite" className={styles.stack}>
                  {NOTES.map(({ reminder }, index) => {
                    const at = off.indexOf(index)
                    return (
                      <div
                        className={`${styles.card} ${reminder.title ? "" : styles.plain}`}
                        hidden={at < 0}
                        key={reminder.text}
                        style={{ order: -at }}
                      >
                        {reminder.title && (
                          <>
                            <img alt="" src={`${MEDIA}/appicon.png`} />
                            <b>{reminder.title}</b>
                          </>
                        )}
                        <span>{reminder.text}</span>
                      </div>
                    )
                  })}
                </div>
              </div>
            </div>
            {NOTES.map((note, index) => (
              <Note
                key={note.text}
                note={note}
                onThrow={(way) => throwNote(index, way)}
                ref={(element) => {
                  notes.current[index] = element
                }}
              />
            ))}
            <div className={styles.pay} hidden={!done}>
              <p>{HEADLINE_DONE}</p>
              <a className={styles.button} href="/join">
                Start your house
              </a>
            </div>
          </div>
          <button
            className={styles.clear}
            onClick={done ? putBack : throwAll}
            ref={clear}
            type="button"
          >
            {done ? "Put them back" : "Throw them all"}
          </button>
        </div>
      </div>
    </section>
  )
}

/** Where a drag started and is now, and its speed in pixels per frame. */
type Drag = { x: number; y: number; toX: number; toY: number; vx: number; vy: number; at: number }

function Note({
  note,
  onThrow,
  ref,
}: {
  note: FridgeNote
  onThrow: (way: Throw) => void
  ref: (element: HTMLButtonElement | null) => void
}) {
  const drag = useRef<Drag | null>(null)
  return (
    <button
      className={styles.note}
      onClick={() => onThrow({ vx: Math.random() < 0.5 ? -6 : 6, vy: -7, x: 0, y: 0 })}
      // The browser took over: an up or down swipe scrolls the page (touch-action).
      onPointerCancel={(event) => {
        drag.current = null
        event.currentTarget.style.transform = ""
      }}
      onPointerDown={(event) => {
        if (event.button !== 0) return
        const { clientX: x, clientY: y } = event
        drag.current = { x, y, toX: x, toY: y, vx: 0, vy: 0, at: performance.now() }
        event.currentTarget.setPointerCapture(event.pointerId)
      }}
      onPointerMove={(event) => {
        const from = drag.current
        if (!from) return
        const { clientX: x, clientY: y } = event
        const now = performance.now()
        const passed = Math.max(8, now - from.at) / 16
        drag.current = {
          ...from,
          vx: from.vx * 0.5 + ((x - from.toX) / passed) * 0.5,
          vy: from.vy * 0.5 + ((y - from.toY) / passed) * 0.5,
          toX: x,
          toY: y,
          at: now,
        }
        event.currentTarget.style.transform = `translate(${x - from.x}px,${y - from.y}px)`
      }}
      onPointerUp={() => {
        const way = drag.current
        drag.current = null
        if (!way) return
        const [x, y] = [way.toX - way.x, way.toY - way.y]
        // A tap is left to the click that follows.
        if (Math.hypot(x, y) > TAP) onThrow({ vx: way.vx, vy: Math.min(way.vy, 10) - 3, x, y })
      }}
      ref={ref}
      style={place(note)}
      type="button"
    >
      <img alt="" draggable={false} src={note.magnet} />
      {note.text}
    </button>
  )
}
