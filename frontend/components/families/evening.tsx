"use client"
/* eslint-disable @next/next/no-img-element -- images are unoptimized here, and these are webp */
import { useRef } from "react"
import { LogoMark } from "@/components/landing/v8/logo"
import { PlayPause } from "@/components/public-page/parts"
import { useSlides } from "@/components/public-page/slides"
import { EVENING, EVENING_IN_WORDS, PICTURES } from "./content"
import styles from "./families.module.css"

/** How long each time shows, in milliseconds. */
const TIME = 3000
const REMINDERS = EVENING.slice(0, -1)
const END = EVENING.length - 1

/** One evening on Leo's phone: three reminders, and then he does it. */
export function Evening() {
  const phone = useRef<HTMLDivElement>(null)
  const { at, playing, picked, pick, playOrPause } = useSlides({
    count: EVENING.length,
    time: TIME,
    share: 0.4,
    calmAt: END,
    show: phone,
  })
  const now = EVENING[at]
  return (
    <section className={styles.evening} data-bar="" data-time={now.time}>
      <div className={styles.wrap}>
        <div className={styles.about}>
          <h2>
            <span>You say nothing.</span> <span>It still gets done.</span>
          </h2>
          <p className={styles.lead}>
            The app reminds whoever’s turn it is, at the time you set, and once more if it’s late.
          </p>
          <p className={styles.unseen}>{EVENING_IN_WORDS}</p>
          <div aria-hidden="true" className={styles.counts}>
            <div>
              <b>0</b>
              <span>times you asked</span>
            </div>
            <div>
              <b>{Math.min(at + 1, REMINDERS.length)}</b>
              <span>times the app did</span>
            </div>
          </div>
          {/* On top of each other: the longest keeps the room. */}
          <div aria-hidden="true" className={styles.you}>
            {EVENING.map(({ time, you }, index) => (
              <p data-shows={index === at || undefined} key={time}>
                {you}
              </p>
            ))}
          </div>
          <p aria-live="polite" className={styles.unseen}>
            {picked ? `${now.title}. ${now.text} ${now.you}` : ""}
          </p>
          <div aria-label="Time of the evening" className={styles.times} role="group">
            {EVENING.map(({ time }, index) => (
              <button
                aria-pressed={index === at}
                key={time}
                onClick={() => pick(index)}
                type="button"
              >
                {time}
              </button>
            ))}
            <PlayPause className={styles.halt} onClick={playOrPause} playing={playing} />
          </div>
        </div>
        <div aria-hidden="true" className={styles.phone} ref={phone}>
          <small>Leo’s phone</small>
          <time>{now.time}</time>
          <div className={styles.reminders}>
            {REMINDERS.map(({ time, title, text }, index) => (
              <div data-shows={index <= at || undefined} key={time}>
                <i>
                  <LogoMark id={`reminder-${index}`} />
                </i>
                <p>
                  <b>{title}</b>
                  {text}
                </p>
                <small>{time}</small>
              </div>
            ))}
          </div>
          <div className={styles.did} data-shows={at === END || undefined}>
            <img alt="" height={279} loading="lazy" src={`${PICTURES}/bowls2.webp`} width={302} />
            <b>{EVENING[END].title}</b>
            <span>{EVENING[END].text}</span>
          </div>
        </div>
      </div>
    </section>
  )
}
