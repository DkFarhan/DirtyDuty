"use client"

import type { CSSProperties } from "react"
import { useReducedMotion } from "@/lib/progress/motion"
import styles from "./confetti.module.css"

/** Mint, gold, sky and champagne, as in the level-up and rank-up designs. */
const COLORS = ["#9ff5ec", "#e9c77b", "#7fb8ff", "#f7f7f0", "#76e9de", "#f4d58d"]

/** A small deterministic generator, so the burst looks the same in every capture. */
function seeded(seed: number) {
  let state = seed
  return () => {
    state = (state * 1664525 + 1013904223) % 4294967296
    return state / 4294967296
  }
}

const PIECES = (() => {
  const random = seeded(7)
  return Array.from({ length: 28 }, (_, index) => {
    const angle = (index / 28) * Math.PI * 2 + random() * 0.4
    const distance = 120 + random() * 110
    return {
      color: COLORS[index % COLORS.length],
      dx: Math.round(Math.cos(angle) * distance),
      // Up and out, then gravity: the end point sits lower than the launch.
      dy: Math.round(Math.sin(angle) * distance * 0.7 + 90 + random() * 60),
      rotate: Math.round(random() * 540 - 270),
      round: random() < 0.25,
      width: 3 + random() * 1.8,
      height: 10 + random() * 6,
      delay: Math.round(random() * 90),
    }
  })
})()

/**
 * One confetti burst (~28 pieces, 1.3s) from the point given, starting at {@code delayMs}. Only for
 * level-up and rank-up; nothing at all under reduced motion.
 */
export function Confetti({
  originY = "32%",
  delayMs = 500,
}: {
  originY?: string
  delayMs?: number
}) {
  const reduced = useReducedMotion()
  if (reduced) return null
  return (
    <div aria-hidden="true" className={styles.burst} style={{ "--cf-y": originY } as CSSProperties}>
      {PIECES.map((piece, index) => (
        <span
          className={piece.round ? `${styles.piece} ${styles.round}` : styles.piece}
          data-pg-motion=""
          key={index}
          style={
            {
              "--cf-color": piece.color,
              "--cf-dx": `${piece.dx}px`,
              "--cf-dy": `${piece.dy}px`,
              "--cf-rot": `${piece.rotate}deg`,
              "--cf-w": `${piece.width}px`,
              "--cf-h": `${piece.round ? piece.width + 2 : piece.height}px`,
              animationDelay: `${delayMs + piece.delay}ms`,
            } as CSSProperties
          }
        />
      ))}
    </div>
  )
}
