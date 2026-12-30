"use client"
/* eslint-disable @next/next/no-img-element -- images are unoptimized here, and these are webp */
import { useEffect, useRef, useState, type CSSProperties, type ReactNode } from "react"
import { Words } from "@/components/public-page/words"
import { AFTER, BEFORE, MESSES, PICTURES } from "./content"
import styles from "./families.module.css"

/** "Find out who's next" does one mess after another, this many milliseconds apart. */
const NEXT_AFTER_MS = 330

/**
 * The first screen: five messes that nobody did. A tap turns one into its clean twin and its tag
 * into a name, and the page a step from yellow to mint. {@link children} stands under the words.
 */
export function Kitchen({ children }: { children: ReactNode }) {
  /** What is done, in the order it got done. */
  const [did, setDid] = useState<number[]>([])
  const timers = useRef<number[]>([])
  const done = did.length === MESSES.length
  const [now, other] = done ? [AFTER, BEFORE] : [BEFORE, AFTER]
  const last = did.at(-1)

  const stop = () => {
    timers.current.forEach((timer) => window.clearTimeout(timer))
    timers.current = []
  }
  useEffect(() => stop, [])

  const clean = (index: number) =>
    setDid((before) => (before.includes(index) ? before : [...before, index]))
  const cleanAll = () => {
    stop()
    const rest = MESSES.map((_, index) => index).filter((index) => !did.includes(index))
    timers.current = rest.map((index, k) =>
      window.setTimeout(() => clean(index), k * NEXT_AFTER_MS),
    )
  }
  const messUp = () => {
    stop()
    setDid([])
  }

  return (
    <section
      className={styles.home}
      data-bar=""
      style={{ "--p": did.length / MESSES.length } as CSSProperties}
    >
      <i aria-hidden="true" className={styles.mint} />
      <i aria-hidden="true" className={styles.grain} />
      <div className={`${styles.wrap} ${styles.first}`}>
        <div className={styles.say}>
          <Words now={now} other={other} styles={styles} />
          {children}
        </div>
        <div className={styles.scene}>
          <div className={styles.kitchen}>
            <i aria-hidden="true" className={styles.tiles} />
            <i aria-hidden="true" className={styles.counter} />
            {MESSES.map(({ name, place, dirty, clean: twin, who }, index) => {
              const off = did.includes(index)
              return (
                // Done, it stays where it is and keeps the keyboard's focus.
                <button
                  aria-disabled={off}
                  className={`${styles.thing} ${styles[place]} ${off ? styles.off : ""}`}
                  key={name}
                  onClick={() => clean(index)}
                  type="button"
                >
                  <span className={styles.unseen}>{name}: </span>
                  <img
                    alt=""
                    className={styles.dirty}
                    draggable={false}
                    height={dirty[2]}
                    src={`${PICTURES}/${dirty[0]}.webp`}
                    width={dirty[1]}
                  />
                  {/* Loads with the page, after what shows, so that it is there on the first tap. */}
                  <img
                    alt=""
                    className={styles.clean}
                    decoding="sync"
                    draggable={false}
                    fetchPriority="low"
                    height={twin[2]}
                    src={`${PICTURES}/${twin[0]}.webp`}
                    width={twin[1]}
                  />
                  <span className={styles.tag}>
                    <em>Nobody</em>
                    <b>
                      {who}
                      <span> did it</span>
                    </b>
                  </span>
                </button>
              )
            })}
          </div>
          <div className={styles.under}>
            <p aria-live="polite" className={styles.unseen}>
              {last === undefined ? "" : MESSES[last].tell}
            </p>
            {/* On top of each other: the longest keeps the room. */}
            <div aria-hidden="true" className={styles.tell}>
              {MESSES.map(({ name, tell }, index) => (
                <p data-shows={index === last || undefined} key={name}>
                  {tell}
                </p>
              ))}
            </div>
            <button className={styles.again} onClick={done ? messUp : cleanAll} type="button">
              {done ? "Mess it up again" : "Find out who’s next"}
            </button>
          </div>
        </div>
      </div>
    </section>
  )
}
