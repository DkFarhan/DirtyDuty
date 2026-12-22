import { ChevronLeft } from "lucide-react"
import styles from "./sub-screen-header.module.css"

/** The class every sub-screen H1 uses: Libre Baskerville at 25px (F27). */
export const subScreenTitleClass = styles.title

/**
 * The Back button every sub-screen header uses (F27): a 40×40 tile with a 44px hit area and the
 * ‹ chevron. `className` adds the screen's colours (border, background, accent).
 */
export function SubScreenBackButton({
  onClick,
  className,
  label = "Back",
}: {
  onClick: () => void
  className?: string
  label?: string
}) {
  return (
    <button
      aria-label={label}
      className={className ? `${styles.backButton} ${className}` : styles.backButton}
      onClick={onClick}
      type="button"
    >
      <ChevronLeft aria-hidden="true" className={styles.backIcon} strokeWidth={1.8} />
    </button>
  )
}
