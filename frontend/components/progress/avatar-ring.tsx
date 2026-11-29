import type { CSSProperties } from "react"
import { cn } from "@/lib/utils"
import styles from "./avatar-ring.module.css"

export type AvatarRingProps = {
  initial: string
  /** Face gradient pair. */
  colors: readonly [string, string]
  /** 0–1. Changes animate the fill over --dur-fill (instantly under reduced motion). */
  progress: number
  size?: number
  ring?: "weekly" | "rank"
  className?: string
  label?: string
}

export function AvatarRing({
  initial,
  colors,
  progress,
  size = 48,
  ring = "weekly",
  className,
  label,
}: AvatarRingProps) {
  const clamped = Math.min(1, Math.max(0, Number.isFinite(progress) ? progress : 0))
  const style = {
    "--ar-size": `${size}px`,
    "--ar-face-a": colors[0],
    "--ar-face-b": colors[1],
    "--pg-p": clamped * 100,
  } as CSSProperties

  return (
    <div
      className={cn(styles.ring, ring === "rank" && styles.rank, className)}
      style={style}
      // label="" marks the ring decorative (e.g. inside a labelled button).
      role={label === "" ? undefined : "img"}
      aria-label={
        label === "" ? undefined : (label ?? `${initial}, ${Math.round(clamped * 100)}% this week`)
      }
      aria-hidden={label === "" ? true : undefined}
      data-progress={clamped}
    >
      <span className={styles.track} />
      <span className={styles.arc} />
      <span className={styles.face} aria-hidden="true">
        {initial}
      </span>
    </div>
  )
}
