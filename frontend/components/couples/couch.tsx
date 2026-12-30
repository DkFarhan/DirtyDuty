"use client"
/* eslint-disable @next/next/no-img-element -- images are unoptimized here, and these are webp */
import type { CSSProperties, ReactNode } from "react"
import { Throwable, useThrowables } from "@/components/public-page/throwable"
import { AFTER, BEFORE, PICTURES, THINGS } from "./content"
import styles from "./couples.module.css"

/** "Clear the couch" clears one thing after another, this many milliseconds apart. */
const NEXT_AFTER_MS = 330

/**
 * The first screen: two pillows with the chores between them. Each thing taken off brings the
 * pillows closer and the evening nearer; {@link children} stands under the words.
 */
export function Couch({ children }: { children: ReactNode }) {
  const { off, done, throwOne, throwAll, putBack, button, hold } = useThrowables(THINGS.length, {
    gapMs: NEXT_AFTER_MS,
    all: { vx: 7, vy: -11, x: 0, y: 0 },
  })
  const [now, other] = done ? [AFTER, BEFORE] : [BEFORE, AFTER]
  const last = off.at(-1)
  return (
    <section
      className={`${styles.couch} ${off.length > 2 ? styles.dark : ""} ${done ? styles.clear : ""}`}
      data-bar=""
      style={{ "--p": off.length / THINGS.length } as CSSProperties}
    >
      <i aria-hidden="true" className={styles.evening} />
      <i aria-hidden="true" className={styles.grain} />
      <div className={`${styles.wrap} ${styles.first}`}>
        <div className={styles.say}>
          {/* The words that don't show keep the room for the longer of the two. */}
          <div className={styles.words}>
            <div>
              <h1>{now.title}</h1>
              <p className={styles.lead}>{now.lead}</p>
            </div>
            <div aria-hidden="true">
              <p className={styles.title}>{other.title}</p>
              <p className={styles.lead}>{other.lead}</p>
            </div>
          </div>
          {children}
        </div>
        <div className={styles.scene}>
          <div className={styles.sofa}>
            <img alt="" height={611} src={`${PICTURES}/couch.webp`} width={1375} />
            <img
              alt=""
              className={`${styles.pillow} ${styles.left}`}
              height={364}
              src={`${PICTURES}/pillow1.webp`}
              width={392}
            />
            <img
              alt=""
              className={`${styles.pillow} ${styles.right}`}
              height={364}
              src={`${PICTURES}/pillow2.webp`}
              width={385}
            />
            <img
              alt=""
              className={styles.blanket}
              height={274}
              src={`${PICTURES}/blanket.webp`}
              width={445}
            />
            <img
              alt=""
              className={styles.popcorn}
              height={328}
              src={`${PICTURES}/popcorn.webp`}
              width={357}
            />
            {THINGS.map(({ name, picture, size, wide, x, y }, index) => (
              <Throwable
                aria-label={name}
                className={styles.thing}
                key={name}
                onThrow={(way) => throwOne(index, way)}
                ref={hold(index)}
                style={{ "--w": `${wide}%`, "--x": `${x}%`, "--y": `${y}%` } as CSSProperties}
                tap={{ vx: 7, vy: -10 }}
              >
                <img alt="" draggable={false} height={size[1]} src={picture} width={size[0]} />
              </Throwable>
            ))}
          </div>
          <div className={styles.under}>
            <p aria-live="polite" className={styles.tell}>
              {last === undefined ? "" : THINGS[last].tell}
            </p>
            <button
              className={styles.again}
              onClick={done ? putBack : throwAll}
              ref={button}
              type="button"
            >
              {done ? "Put it all back" : "Clear the couch"}
            </button>
          </div>
        </div>
      </div>
    </section>
  )
}
