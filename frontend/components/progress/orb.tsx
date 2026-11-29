"use client"

import { type CSSProperties, useRef } from "react"
import { usePauseWhenHidden } from "@/lib/progress/motion"
import { ORB_PALETTES, type OrbName } from "@/lib/progress/orbs"
import { cn } from "@/lib/utils"
import styles from "./orb.module.css"

export type OrbState = "earned" | "current" | "locked"

export type OrbProps = {
  name: OrbName
  /** Diameter in px. */
  size?: number
  state?: OrbState
  className?: string
  /** Accessible label; defaults to the orb's name and state. Pass "" to hide it from AT. */
  label?: string
}

export function Orb({ name, size = 96, state = "earned", className, label }: OrbProps) {
  const ref = useRef<HTMLDivElement>(null)
  usePauseWhenHidden(ref)
  const palette = ORB_PALETTES[name]
  const [centre, middle, edge] = palette.body

  const style = {
    "--orb-size": `${size}px`,
    "--orb-centre": centre,
    "--orb-middle": middle,
    "--orb-edge": edge,
    "--orb-swirl-a": palette.swirlA.join(", "),
    "--orb-swirl-b": palette.swirlB.join(", "),
    "--orb-glow": palette.glow,
    "--orb-glow-opacity": palette.glowOpacity,
    "--orb-rim-end": palette.rimEnd,
  } as CSSProperties

  const accessibleLabel = label ?? `${palette.label} orb, ${state}`

  return (
    <div
      ref={ref}
      className={cn(styles.orb, styles[state], className)}
      style={style}
      role={accessibleLabel ? "img" : undefined}
      aria-label={accessibleLabel || undefined}
      aria-hidden={accessibleLabel ? undefined : true}
      data-orb={name}
      data-state={state}
    >
      <span className={cn(styles.layer, styles.glow)} />
      <span className={cn(styles.layer, styles.body)} />
      <span className={cn(styles.layer, styles.clip)}>
        <span className={cn(styles.layer, styles.swirlA)} data-pg-motion="" />
        <span className={cn(styles.layer, styles.swirlB)} data-pg-motion="" />
        <span className={cn(styles.layer, styles.shade)} />
        <span className={cn(styles.layer, styles.specular)} data-pg-motion="" />
      </span>
      <span className={cn(styles.layer, styles.rim)} />
    </div>
  )
}
