"use client"

import { type CSSProperties, useEffect, useRef } from "react"
import {
  type CompletionFloat as FloatState,
  useProgressMoments,
} from "@/lib/progress/moments-context"
import { useReducedMotion } from "@/lib/progress/motion"
import { cn } from "@/lib/utils"
import styles from "./completion-float.module.css"

/** Appears 180ms after the tap; rises, then drifts to the ring, over 700ms in all. */
const APPEAR_MS = 180
const FLOAT_MS = 700
/** Reduced motion: fades in place, holds, fades out. */
const STILL_MS = 900

/** The "+N" float from the app's moments state. */
export function CompletionFloatLayer() {
  const { float, endFloat } = useProgressMoments()
  if (!float) return null
  return <CompletionFloat float={float} key={float.id} onDone={() => endFloat(float.id)} />
}

/**
 * A mint "+N" pill rising 10px out of the Complete button, then drifting to the header avatar ring
 * while shrinking to 0.7 and fading. Late completions get a plain mist "+N · late" (no glow). Under
 * reduced motion it only fades in and out where it is.
 */
export function CompletionFloat({ float, onDone }: { float: FloatState; onDone: () => void }) {
  const ref = useRef<HTMLDivElement>(null)
  const reduced = useReducedMotion()
  const done = useRef(onDone)
  useEffect(() => {
    done.current = onDone
  }, [onDone])

  useEffect(() => {
    const element = ref.current
    if (!element) return
    const finish = () => done.current()
    if (typeof element.animate !== "function") {
      const timer = window.setTimeout(finish, APPEAR_MS + FLOAT_MS)
      return () => window.clearTimeout(timer)
    }
    const dx = float.to && !reduced ? float.to.x - float.from.x : 0
    const dy = float.to && !reduced ? float.to.y - float.from.y : -10
    const keyframes: Keyframe[] = reduced
      ? [{ opacity: 0 }, { opacity: 1, offset: 0.17 }, { opacity: 1, offset: 0.8 }, { opacity: 0 }]
      : [
          { opacity: 0, transform: "translate(0, 0) scale(0.9)" },
          { opacity: 1, transform: "translate(0, -10px) scale(1)", offset: 0.22 },
          { opacity: 1, transform: "translate(0, -10px) scale(1)", offset: 0.34 },
          { opacity: 0, transform: `translate(${dx}px, ${dy}px) scale(0.7)` },
        ]
    const animation = element.animate(keyframes, {
      duration: reduced ? STILL_MS : FLOAT_MS,
      delay: reduced ? 0 : APPEAR_MS,
      easing: "cubic-bezier(0.2, 0.8, 0.2, 1)",
      fill: "both",
    })
    animation.onfinish = finish
    return () => {
      animation.onfinish = null
      animation.cancel()
    }
  }, [float, reduced])

  return (
    <div
      aria-hidden="true"
      className={styles.anchor}
      style={
        { "--float-x": `${float.from.x}px`, "--float-y": `${float.from.y}px` } as CSSProperties
      }
    >
      <div
        className={cn(styles.pill, float.late && styles.late)}
        data-late={float.late ? "true" : "false"}
        ref={ref}
      >
        {float.late ? `+${float.points} · late` : `+${float.points}`}
      </div>
    </div>
  )
}
