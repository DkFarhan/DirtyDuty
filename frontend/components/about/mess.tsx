"use client"

import { useRef } from "react"
import styles from "./about.module.css"
import { runMess } from "./mess-scene"
import { useFoodScene } from "./scene"

/** The first screen's food: it fills "Dirty" and drips into the red below. */
export function Mess() {
  const canvas = useRef<HTMLCanvasElement>(null)
  useFoodScene(canvas, runMess)
  return <canvas aria-hidden="true" data-sponge={styles.hand} ref={canvas} />
}
