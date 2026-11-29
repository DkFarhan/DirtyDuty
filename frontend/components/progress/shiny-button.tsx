import type { ButtonHTMLAttributes } from "react"
import { cn } from "@/lib/utils"
import styles from "./shiny-button.module.css"

export type ShinyButtonProps = ButtonHTMLAttributes<HTMLButtonElement> & {
  /** Gold only for earned moments (claiming an award, rank-up); mint for everything else. */
  tone?: "mint" | "gold"
  fullWidth?: boolean
}

export function ShinyButton({
  tone = "mint",
  fullWidth = false,
  className,
  type = "button",
  ...props
}: ShinyButtonProps) {
  return (
    <button
      {...props}
      type={type}
      data-pg-motion=""
      className={cn(styles.button, styles[tone], fullWidth && styles.fullWidth, className)}
    />
  )
}
