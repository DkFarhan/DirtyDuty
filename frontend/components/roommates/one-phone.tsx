"use client"
/* eslint-disable @next/next/no-img-element -- images are unoptimized here, and these are webp */
import { useRef, type CSSProperties } from "react"
import { PlayPause } from "@/components/public-page/parts"
import { useSlides } from "@/components/public-page/slides"
import { POINTS } from "./content"
import styles from "./roommates.module.css"

/** How long each point shows, in milliseconds. */
const TIME = 4200

/**
 * One phone and three points about it. They play by themselves while the phone is on screen; a tap
 * on a point or on the phone stops it there. A tap on the phone goes one point on first: on upright
 * phones only one point shows, so it is the way to the others.
 */
export function OnePhone() {
  const box = useRef<HTMLDivElement>(null)
  const show = useRef<HTMLDivElement>(null)
  const { at, playing, seen, pick, playOrPause } = useSlides({
    count: POINTS.length,
    time: TIME,
    share: 0.45,
    show,
    bar: box,
  })

  return (
    <div className={styles.one} data-point={at} ref={box}>
      <div className={styles.points}>
        {POINTS.map((point, index) => (
          <button
            aria-pressed={index === at}
            key={point.name}
            onClick={() => pick(index)}
            type="button"
          >
            <b>{point.name}</b>
            <span>{point.text}</span>
            <i />
          </button>
        ))}
      </div>
      <div className={styles.show} onClick={() => pick((at + 1) % POINTS.length)} ref={show}>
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
        <PlayPause className={styles.halt} onClick={playOrPause} playing={playing} />
      </div>
    </div>
  )
}
