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
}

export function MedalArt({
  icon: Icon,
  size = 64,
  locked = false,
  className,
  label,
}: MedalArtProps) {
  return (
    <div
      className={cn(styles.medal, locked && styles.locked, className)}
      style={{ "--medal-size": `${size}px` } as CSSProperties}
      role={label ? "img" : undefined}
      aria-label={label}
      aria-hidden={label ? undefined : true}
      data-locked={locked ? "true" : "false"}
    >
      <div className={styles.face}>
        <Icon size={Math.round(size * 0.34)} strokeWidth={1.65} aria-hidden="true" />
      </div>
    </div>
  )
}
