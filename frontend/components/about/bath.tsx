"use client"

import { useRef } from "react"
import { runBath } from "./bath-scene"
import { useFoodScene } from "./scene"

/** The name at the end: scrolling pulls a sponge over "Dirty" and leaves it clean. */
export function Bath() {
  const canvas = useRef<HTMLCanvasElement>(null)
  useFoodScene(canvas, runBath)
  return <canvas aria-hidden="true" ref={canvas} />
}
