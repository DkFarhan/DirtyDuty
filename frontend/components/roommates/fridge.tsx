"use client"
/* eslint-disable @next/next/no-html-link-for-pages -- normal page loads on purpose: the app has a root layout of its own */
/* eslint-disable @next/next/no-img-element -- images are unoptimized here, and these are webp */
import type { CSSProperties, ReactNode } from "react"
import { MEDIA } from "@/components/landing/v8/content"
import shared from "@/components/public-page/public-page.module.css"
import { Throwable, useThrowables } from "@/components/public-page/throwable"
import { HEADLINE, HEADLINE_DONE, NOTES, type FridgeNote } from "./content"
import styles from "./roommates.module.css"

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

/**
 * The first screen: the headline, the words under it ({@link children}) and the fridge. Its notes
 * come off by dragging, swiping, tapping or the keyboard, and each becomes a reminder on the phone.
 */
export function Fridge({ children }: { children: ReactNode }) {
  const { off, done, throwOne, throwAll, putBack, button, hold } = useThrowables(NOTES.length, {
    gapMs: NEXT_AFTER_MS,
    all: { vx: 5, vy: -8, x: 0, y: 0 },
  })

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
              <Throwable
                className={styles.note}
                key={note.text}
                onThrow={(way) => throwOne(index, way)}
                ref={hold(index)}
                style={place(note)}
                tap={{ vx: 6, vy: -7 }}
              >
                <img alt="" draggable={false} src={note.magnet} />
                {note.text}
              </Throwable>
            ))}
            <div className={styles.pay} hidden={!done}>
              <p>{HEADLINE_DONE}</p>
              <a className={shared.button} href="/join">
                Start your house
              </a>
            </div>
          </div>
          <button
            className={styles.clear}
            onClick={done ? putBack : throwAll}
            ref={button}
            type="button"
          >
            {done ? "Put them back" : "Throw them all"}
          </button>
        </div>
      </div>
    </section>
  )
}
