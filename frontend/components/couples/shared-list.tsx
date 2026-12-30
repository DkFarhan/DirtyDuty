"use client"
/* eslint-disable @next/next/no-img-element -- images are unoptimized here, and these are webp */
import { useEffect, useLayoutEffect, useMemo, useRef, useState } from "react"
import { useCalm } from "@/components/public-page/calm"
import { PlayPause } from "@/components/public-page/parts"
import { LIST_IN_WORDS, LIST_POINTS, PICTURES } from "./content"
import { endOf, lengthOf, sceneAt, stepsBy, THINGS_OF, type Scene } from "./list-story"
import { ListsTab } from "./lists-tab"
import styles from "./couples.module.css"

/** The pictures of the things on the counter: file, and size in pixels. */
const THINGS: Record<string, [file: string, width: number, height: number]> = {
  Milk: ["milk", 173, 428],
  "Dish soap": ["soap", 185, 461],
  Eggs: ["eggs", 364, 360],
  Coffee: ["coffee", 231, 404],
  Tent: ["tent", 483, 334],
  Sunscreen: ["sunscreen", 189, 395],
  Speaker: ["speaker", 387, 394],
  Cake: ["cake", 375, 395],
  Balloons: ["balloons", 348, 472],
  Present: ["gift", 303, 336],
}

/**
 * One phone on a counter plays three points about the shared list. What is missing stands beside it
 * as a shadow until somebody brings it. It plays only while it is on screen and the tab in front.
 */
export function SharedList({ children }: { children: string }) {
  const [part, setPart] = useState(0)
  const [steps, setSteps] = useState(0)
  /** Counts up with every start of a point, so that the same one can start again. */
  const [run, setRun] = useState(0)
  const [playing, setPlaying] = useState(true)
  const [visible, setVisible] = useState(false)
  /** From then on the pictures of the later lists load too. */
  const [seen, setSeen] = useState(false)
  const calm = useCalm()
  const box = useRef<HTMLElement>(null)
  const shelf = useRef<HTMLDivElement>(null)
  /** How far into the point it is, in milliseconds. */
  const time = useRef(0)

  const { scene, tap } = useMemo(
    () => sceneAt(part, calm ? endOf(part) : steps),
    [part, steps, calm],
  )

  useEffect(() => {
    const eye = new IntersectionObserver(
      (entries) => {
        const { isIntersecting } = entries.at(-1)!
        setVisible(isIntersecting)
        if (isIntersecting) setSeen(true)
      },
      { threshold: 0.3 },
    )
    eye.observe(shelf.current!)
    return () => eye.disconnect()
  }, [])

  useEffect(() => {
    const fill = (share: number) => box.current!.style.setProperty("--played", String(share))
    if (calm) return fill(1)
    const length = lengthOf(part)
    fill(time.current / length)
    if (!playing || !visible) return
    let last = performance.now()
    let frame = 0
    // No frames come while the tab is in the background, and the time away doesn't count.
    const tick = (now: number) => {
      time.current += Math.min(100, Math.max(0, now - last))
      last = now
      if (time.current >= length) {
        time.current = 0
        setPart((part + 1) % LIST_POINTS.length)
        setSteps(0)
        setRun((before) => before + 1)
        return
      }
      setSteps(stepsBy(part, time.current))
      fill(time.current / length)
      frame = requestAnimationFrame(tick)
    }
    frame = requestAnimationFrame(tick)
    return () => cancelAnimationFrame(frame)
  }, [calm, part, playing, run, visible])

  const play = (index: number) => {
    time.current = 0
    setPart(index)
    setSteps(0)
    setRun((before) => before + 1)
    setPlaying(true)
  }

  return (
    <section
      className={`${styles.list} ${[styles.shopping, styles.weekend, styles.party][scene.at]}`}
      data-bar=""
      ref={box}
    >
      <div className={styles.wrap}>
        <h2>{children}</h2>
        <div className={styles.shelf} data-point={part} ref={shelf}>
          <p className={styles.unseen}>{LIST_IN_WORDS}</p>
          <div aria-hidden="true">
            <Phone key={scene.who} scene={scene} turned={run > 0} />
            {THINGS_OF.map((names, list) => (
              <div className={styles.things} hidden={list !== scene.at} key={names[0]}>
                {names.map((name) => {
                  const [file, width, height] = THINGS[name]
                  const thing = scene.things.find((one) => one.name === name)
                  return (
                    <span
                      className={`${styles.good} ${styles[file]}`}
                      data-is={thing?.is}
                      key={name}
                    >
                      <img
                        alt=""
                        height={height}
                        loading={seen ? "eager" : "lazy"}
                        src={`${PICTURES}/${file}.webp`}
                        width={width}
                      />
                      {thing?.by && (thing.is === "wanted" || list > 0) && (
                        <b>{thing.by}’s on it</b>
                      )}
                    </span>
                  )
                })}
              </div>
            ))}
            {tap && !calm && <Finger key={`${run} ${tap.step}`} on={tap.on} />}
          </div>
          {!calm && (
            <PlayPause
              className={styles.halt}
              onClick={() => setPlaying(!playing)}
              playing={playing}
            />
          )}
        </div>
      </div>
      <div className={styles.panel} data-bar="">
        <div className={`${styles.wrap} ${styles.points}`}>
          {LIST_POINTS.map(({ name, text }, index) => (
            <button
              aria-pressed={index === part}
              key={name}
              onClick={() => play(index)}
              type="button"
            >
              <i />
              <b>{name}</b>
              <span>{text}</span>
            </button>
          ))}
        </div>
      </div>
    </section>
  )
}

/** It turns around when it becomes the other one's. */
function Phone({ scene, turned }: { scene: Scene; turned: boolean }) {
  const [turns] = useState(turned)
  return (
    <div className={`${styles.mobile} ${turns ? styles.turns : ""}`}>
      <em className={scene.who === "Sam" ? styles.sam : undefined}>{scene.who}’s phone</em>
      <ListsTab scene={scene} />
    </div>
  )
}

/** A finger's tap on the part of the phone called {@link on}. */
function Finger({ on }: { on: string }) {
  const tip = useRef<HTMLElement>(null)
  useLayoutEffect(() => {
    const finger = tip.current!
    const room = finger.parentElement!.parentElement!
    const target = room.querySelector(`[data-tap="${on}"]`)?.getBoundingClientRect()
    if (!target) return
    const from = room.getBoundingClientRect()
    finger.style.left = `${target.left + target.width / 2 - from.left}px`
    finger.style.top = `${target.top + target.height / 2 - from.top}px`
  }, [on])
  return <i className={styles.finger} ref={tip} />
}
