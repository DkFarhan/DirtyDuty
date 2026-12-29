"use client"
/* eslint-disable @next/next/no-img-element -- images are unoptimized here, and these are webp */
import { useEffect, useRef, useState, useSyncExternalStore, type CSSProperties } from "react"
import { POINTS } from "./content"
import styles from "./roommates.module.css"

/** How long each point shows, in milliseconds. */
const TIME = 4200

const CALM = "(prefers-reduced-motion: reduce)"
const onCalm = (changed: () => void) => {
  const query = matchMedia(CALM)
  query.addEventListener("change", changed)
  return () => query.removeEventListener("change", changed)
}

/**
 * One phone and three points about it. They play by themselves while the phone is on screen; a tap
 * on a point or on the phone stops it there. A tap on the phone goes one point on first: on upright
 * phones only one point shows, so it is the way to the others.
 */
export function OnePhone() {
  const [at, setAt] = useState(0)
  /** What the reader chose; until then it plays, unless they asked for less motion. */
  const [chosen, setChosen] = useState<boolean | null>(null)
  const calm = useSyncExternalStore(
    onCalm,
    () => matchMedia(CALM).matches,
    () => false,
  )
  const playing = chosen ?? !calm
  const [visible, setVisible] = useState(false)
  /** From then on the pictures of the other points load too. */
  const [seen, setSeen] = useState(false)
  const box = useRef<HTMLDivElement>(null)
  const show = useRef<HTMLDivElement>(null)
  const spent = useRef(0)

  useEffect(() => {
    const eye = new IntersectionObserver(
      (entries) => {
        const { isIntersecting } = entries.at(-1)!
        setVisible(isIntersecting)
        if (isIntersecting) setSeen(true)
      },
      { threshold: 0.45 },
    )
    eye.observe(show.current!)
    return () => eye.disconnect()
  }, [])

  // The bar of the point that shows: how far its time is, or full while nothing plays.
  useEffect(() => {
    const fill = (share: number) => box.current!.style.setProperty("--p", String(share))
    if (!playing) {
      spent.current = 0
      fill(1)
      return
    }
    fill(spent.current / TIME)
    if (!visible) return
    let last = performance.now()
    let frame = 0
    // No frames come while the tab is in the background, and the time away doesn't count.
    const tick = (now: number) => {
      spent.current += Math.min(100, Math.max(0, now - last))
      last = now
      if (spent.current >= TIME) {
        spent.current = 0
        setAt((current) => (current + 1) % POINTS.length)
      }
      fill(spent.current / TIME)
      frame = requestAnimationFrame(tick)
    }
    frame = requestAnimationFrame(tick)
    return () => cancelAnimationFrame(frame)
  }, [playing, visible])

  const stopAt = (index: number) => {
    setAt(index)
    setChosen(false)
  }

  return (
    <div className={styles.one} data-point={at} ref={box}>
      <div className={styles.points}>
        {POINTS.map((point, index) => (
          <button
            aria-pressed={index === at}
            key={point.name}
            onClick={() => stopAt(index)}
            type="button"
          >
            <b>{point.name}</b>
            <span>{point.text}</span>
            <i />
          </button>
        ))}
      </div>
      <div className={styles.show} onClick={() => stopAt((at + 1) % POINTS.length)} ref={show}>
        <div aria-hidden="true" className={styles.bars}>
          {POINTS.map((point, index) => (
            <i
              key={point.name}
              style={{ "--w": index === at ? "var(--p)" : Number(index < at) } as CSSProperties}
            />
          ))}
        </div>
        {POINTS.map((point, index) => (
          <div
            className={`${styles.phone} ${index === at ? styles.up : ""}`}
            inert={index !== at}
            key={point.name}
          >
            <img
              alt={point.alt}
              height={1704}
              loading={seen ? "eager" : "lazy"}
              src={point.picture}
              style={{ objectPosition: `50% ${point.part}%` }}
              width={786}
            />
          </div>
        ))}
        {/* A tap on the phone does it; this is for the keyboard, where only one point shows. */}
        <button className={styles.next} type="button">
          Next point
        </button>
        <button
          aria-label={playing ? "Pause" : "Play"}
          className={styles.halt}
          onClick={(event) => {
            event.stopPropagation()
            setChosen(!playing)
          }}
          type="button"
        >
          <svg aria-hidden="true" height="14" viewBox="0 0 14 14" width="14">
            <path
              d={playing ? "M2 1h4v12H2zM8 1h4v12H8z" : "M3 1l10 6-10 6z"}
              fill="currentColor"
            />
          </svg>
        </button>
      </div>
    </div>
  )
}
