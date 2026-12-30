"use client"
/* eslint-disable @next/next/no-img-element -- images are unoptimized here, and these are webp */
import { useEffect, useRef, useState, type CSSProperties } from "react"
import { PlayPause } from "@/components/public-page/parts"
import { useSlides } from "@/components/public-page/slides"
import { PICTURES, WEEK } from "./content"
import styles from "./families.module.css"

/** How long each day shows, in milliseconds. */
const TIME = 3800

/** One week, a day at a time: what happens, and what the app does about it. */
export function Week() {
  const box = useRef<HTMLElement>(null)
  const { at, playing, picked, pick, playOrPause } = useSlides({
    count: WEEK.length,
    time: TIME,
    share: 0.4,
    show: box,
  })
  /** The pictures are big: they load once the week is less than a screen away. */
  const [near, setNear] = useState(false)
  useEffect(() => {
    const eye = new IntersectionObserver(
      (entries) => {
        if (!entries.at(-1)!.isIntersecting) return
        setNear(true)
        eye.disconnect()
      },
      { rootMargin: "100% 0px" },
    )
    eye.observe(box.current!)
    return () => eye.disconnect()
  }, [])
  const now = WEEK[at]

  return (
    <section
      className={`${styles.week} ${near ? styles.near : ""}`}
      data-bar=""
      ref={box}
      style={{ "--edge": now.color } as CSSProperties}
    >
      <div className={styles.wrap}>
        <h2>One week at your house.</h2>
        <div aria-label="Days" className={styles.days} role="group">
          {WEEK.map(({ day }, index) => (
            <button aria-pressed={index === at} key={day} onClick={() => pick(index)} type="button">
              {day}
            </button>
          ))}
          <PlayPause className={styles.halt} onClick={playOrPause} playing={playing} />
        </div>
        <p aria-live="polite" className={styles.unseen}>
          {picked ? `${now.title} ${now.text}` : ""}
        </p>
        <div className={styles.stack}>
          {WEEK.map(({ day, title, text, picture: [file, width, height] }, index) => (
            <div className={styles.day} data-shows={index === at || undefined} key={day}>
              <div>
                <h3>{title}</h3>
                <p>{text}</p>
              </div>
              <div className={styles.picture}>
                <img
                  alt=""
                  decoding="sync"
                  // The one that shows comes first.
                  fetchPriority={index === at ? "high" : "low"}
                  height={height}
                  loading={near ? "eager" : "lazy"}
                  src={`${PICTURES}/${file}.webp`}
                  width={width}
                />
              </div>
            </div>
          ))}
        </div>
      </div>
    </section>
  )
}
