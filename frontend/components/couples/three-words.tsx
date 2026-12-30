"use client"
/* eslint-disable @next/next/no-img-element -- images are unoptimized here, and these are webp */
import { useState } from "react"
import { WORDS } from "./content"
import styles from "./couples.module.css"

/** Three huge words. A tap, or the mouse over one, opens its line and brings up its picture. */
export function ThreeWords() {
  const [at, setAt] = useState(0)
  return (
    <section
      className={`${styles.three} ${[styles.remind, styles.trade, styles.thank][at]}`}
      data-bar=""
    >
      <div className={styles.wrap}>
        <div className={styles.big}>
          {WORDS.map(({ word, line }, index) => (
            <button
              aria-pressed={index === at}
              key={word}
              onClick={() => setAt(index)}
              onPointerEnter={(event) => event.pointerType === "mouse" && setAt(index)}
              type="button"
            >
              <b>{word}</b>
              <span>
                <span>
                  <span>{line}</span>
                </span>
              </span>
            </button>
          ))}
        </div>
        <div className={styles.screens}>
          {WORDS.map(({ word, picture, alt, part }, index) => (
            <div
              className={index === at ? `${styles.phone} ${styles.up}` : styles.phone}
              inert={index !== at}
              key={word}
            >
              <img
                alt={alt}
                height={1704}
                loading="lazy"
                src={picture}
                style={{ objectPosition: `50% ${part}%` }}
                width={786}
              />
            </div>
          ))}
        </div>
      </div>
    </section>
  )
}
