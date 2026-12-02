import type { LucideIcon } from "lucide-react"
import type { CSSProperties } from "react"
import { cn } from "@/lib/utils"
import styles from "./medal-art.module.css"

export type MedalArtProps = {
  icon: LucideIcon
  /** Diameter in px. */
  size?: number
  locked?: boolean
  className?: string
  /** Accessible label; omit for a decorative medal. */
  label?: string
  /**
   * Proportions for a small inline medal (Figma Q1's 30px Quest medal): a thicker gold ring and a
   * larger, bolder glyph, so it still reads as a solid gold medal rather than an outline.
   */
  compact?: boolean
}

export function MedalArt({
  icon: Icon,
  size = 64,
  locked = false,
  className,
  label,
  compact = false,
}: MedalArtProps) {
  return (
    <div
      className={cn(styles.medal, compact && styles.compact, locked && styles.locked, className)}
      style={{ "--medal-size": `${size}px` } as CSSProperties}
      role={label ? "img" : undefined}
      aria-label={label}
      aria-hidden={label ? undefined : true}
      data-locked={locked ? "true" : "false"}
    >
      <div className={styles.face}>
        <Icon
          size={Math.round(size * (compact ? 0.43 : 0.34))}
          strokeWidth={compact ? 2 : 1.65}
          aria-hidden="true"
        />
      </div>
    </div>
  )
}
