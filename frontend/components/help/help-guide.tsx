"use client"

import { useEffect, useLayoutEffect, useRef, useState } from "react"
import type { HelpPicture, HelpRing } from "@/lib/help/pictures"
import { HelpScreen } from "./help-screen"
import styles from "./help.module.css"

/** Upright phones and small tablets, where the picture opens under its step (see help.module.css). */
const UPRIGHT = "(max-width: 899px) and (not ((orientation: landscape) and (max-height: 500px)))"

type Step = HelpPicture & { text: string; ring: HelpRing }

/**
 * Steps with the app's own screen: the button to tap is lit, and tapping it goes to the next step.
 * The screen always sits in its step; the styles put it beside the steps where there is room.
 */
export function HelpGuide({ steps }: { steps: Step[] }) {
  // -1: folded away (upright phones only).
  const [at, setAt] = useState(0)
  const [before, setBefore] = useState<string | null>(null)
  const [done, setDone] = useState(false)
  const [upright, setUpright] = useState(false)
  const list = useRef<HTMLOListElement>(null)
  const screen = useRef<HTMLDivElement>(null)
  /** Where the lit screen was on the page before the step changed, so it can stay there. */
  const stay = useRef<number | null>(null)
  const last = steps.length - 1

  useEffect(() => {
    const query = matchMedia(UPRIGHT)
    const changed = () => {
      setUpright(query.matches)
      // Beside the steps the screen is always there.
      if (!query.matches) setAt((current) => Math.max(0, current))
    }
    changed()
    query.addEventListener("change", changed)
    return () => query.removeEventListener("change", changed)
  }, [])

  // The next picture is ready before it's needed; no other one is fetched.
  const next = steps[at + 1]?.src
  useEffect(() => {
    if (!next) return
    const prepare = () => {
      new Image().src = next
    }
    if (document.readyState === "complete") prepare()
    else window.addEventListener("load", prepare, { once: true })
    return () => window.removeEventListener("load", prepare)
  }, [next])

  useLayoutEffect(() => {
    if (stay.current === null || !screen.current) return
    scrollBy({
      top: screen.current.getBoundingClientRect().top - stay.current,
      behavior: "instant",
    })
    screen.current.querySelector("button")?.focus({ preventScroll: true })
    stay.current = null
  }, [at])

  const show = (index: number) => {
    setDone(false)
    setBefore(steps[at]?.src ?? null)
    setAt(index)
  }

  const tapped = () => {
    if (at === last && upright) {
      setAt(-1)
      setDone(true)
      requestAnimationFrame(() => {
        const rows = list.current!
        rows.querySelector<HTMLElement>("li:last-child button")?.focus({ preventScroll: true })
        scrollBy({
          top: rows.getBoundingClientRect().top - 90,
          behavior: matchMedia("(prefers-reduced-motion: reduce)").matches ? "auto" : "smooth",
        })
      })
      return
    }
    stay.current = screen.current!.getBoundingClientRect().top
    show(at < last ? at + 1 : 0)
  }

  return (
    <ol className={`${styles.steps} ${done ? styles.done : ""}`} ref={list}>
      {steps.map((step, index) => {
        const on = index === at
        return (
          <li className={on ? styles.on : undefined} key={step.text + index}>
            <button
              aria-pressed={on}
              className={styles.step}
              onClick={() => show(on && upright ? -1 : index)}
              type="button"
            >
              <span>{step.text}</span>
              <em>
                <span className={styles.showMe}>Show me</span>
                <span className={styles.hide}>Hide</span>
              </em>
            </button>
            {on && (
              <div className={styles.guide}>
                <div className={styles.stick}>
                  <div ref={screen}>
                    <HelpScreen
                      alt={`The app screen for step ${index + 1}`}
                      before={before === step.src ? null : before}
                      picture={step}
                    >
                      <button
                        aria-label={`Step ${index + 1} of ${steps.length}: ${step.text} ${
                          index < last ? "Go to the next step" : upright ? "Finish" : "Start again"
                        }`}
                        className={styles.ring}
                        onClick={tapped}
                        style={{
                          left: `${step.ring.x - step.ring.width / 2}%`,
                          top: `${step.ring.y - step.ring.height / 2}%`,
                          width: `${step.ring.width}%`,
                          height: `${step.ring.height}%`,
                        }}
                        type="button"
                      />
                    </HelpScreen>
                  </div>
                  <p className={styles.hint}>
                    {index < last
                      ? "Tap the lit button to go on."
                      : upright
                        ? "Last step. Tap the lit button to finish."
                        : "That was the last step. Tap to start again."}
                  </p>
                </div>
              </div>
            )}
          </li>
        )
      })}
    </ol>
  )
}
