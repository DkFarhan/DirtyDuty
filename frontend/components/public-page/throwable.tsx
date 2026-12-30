"use client"

import { useEffect, useRef, useState, type CSSProperties, type ReactNode } from "react"
import { isCalm } from "./calm"

/** A swipe or drag shorter than this, in pixels, is a tap. */
const TAP = 6

/** The way something flies off: speed in pixels per 60th of a second, and place in pixels. */
export type Throw = { vx: number; vy: number; x: number; y: number }

/**
 * Things that come off one by one (the fridge's notes, what lies on the couch), or one after
 * another with `throwAll`, `gapMs` apart. The keyboard's focus goes on to the next thing, and from
 * the last one to the button that puts them back.
 */
export function useThrowables(count: number, { gapMs, all }: { gapMs: number; all: Throw }) {
  /** What is off, in the order it came off. */
  const [off, setOff] = useState<number[]>([])
  const things = useRef<(HTMLButtonElement | null)[]>([])
  const button = useRef<HTMLButtonElement>(null)
  /** The same things, known at once; and what still runs: what is flying, the throws to come. */
  const gone = useRef(new Set<number>())
  const frames = useRef(new Map<number, number>())
  const timers = useRef<number[]>([])
  const indexes = Array.from({ length: count }, (_, index) => index)

  const still = () => {
    frames.current.forEach((frame) => cancelAnimationFrame(frame))
    frames.current.clear()
    timers.current.forEach((timer) => window.clearTimeout(timer))
    timers.current = []
  }
  useEffect(() => still, [])

  const throwOne = (index: number, { vx, vy, x, y }: Throw) => {
    const thing = things.current[index]
    if (!thing || gone.current.has(index)) return
    gone.current.add(index)
    setOff((before) => [...before, index])
    if (document.activeElement === thing) {
      const next = indexes.find((i) => !gone.current.has(i))
      const target = (next !== undefined && things.current[next]) || button.current
      // No jump after a tap.
      target?.focus({ preventScroll: !thing.matches(":focus-visible") })
    }
    // While it falls, too: focus on it would be lost when it is gone.
    thing.inert = true
    if (isCalm()) {
      thing.hidden = true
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
      thing.style.transform = `translate(${x}px,${y}px) rotate(${turn}deg)`
      if (y < innerHeight + 300) frames.current.set(index, requestAnimationFrame(fly))
      else thing.hidden = true
    }
    frames.current.set(index, requestAnimationFrame(fly))
  }

  const throwAll = () => {
    const rest = indexes.filter((index) => !gone.current.has(index))
    timers.current.push(
      ...rest.map((index, k) =>
        window.setTimeout(
          () => throwOne(index, { ...all, vx: k % 2 ? all.vx : -all.vx }),
          k * gapMs,
        ),
      ),
    )
  }

  const putBack = () => {
    still()
    gone.current.clear()
    setOff([])
    for (const thing of things.current) {
      if (!thing) continue
      thing.hidden = false
      thing.inert = false
      thing.style.transform = ""
    }
  }

  return {
    off,
    done: off.length === count,
    throwOne,
    throwAll,
    putBack,
    /** For the button that throws them all and puts them back. */
    button,
    hold: (index: number) => (element: HTMLButtonElement | null) => {
      things.current[index] = element
    },
  }
}

/** Where a drag started and is now, and its speed in pixels per frame. */
type Drag = { x: number; y: number; toX: number; toY: number; vx: number; vy: number; at: number }

/** One of them: it comes off by dragging, swiping, tapping or the keyboard. */
export function Throwable({
  tap,
  onThrow,
  ref,
  children,
  ...button
}: {
  /** How it flies after a tap, to either side. */
  tap: { vx: number; vy: number }
  onThrow: (way: Throw) => void
  ref: (element: HTMLButtonElement | null) => void
  children: ReactNode
  className: string
  style: CSSProperties
  "aria-label"?: string
}) {
  const drag = useRef<Drag | null>(null)
  return (
    <button
      {...button}
      onClick={() => onThrow({ ...tap, vx: Math.random() < 0.5 ? -tap.vx : tap.vx, x: 0, y: 0 })}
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
      type="button"
    >
      {children}
    </button>
  )
}
