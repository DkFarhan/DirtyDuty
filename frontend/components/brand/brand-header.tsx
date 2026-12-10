import type { ReactNode } from "react"
import { ProductLogo } from "./product-logo"
import styles from "./brand-header.module.css"

export const BRAND_TAGLINE = "Keep your home running smoothly"

/**
 * The one brand header for the sign-up flow and the app's loading and error screens: a row for
 * the screen's own controls (Back on the left, Sign out on the right), then the centred,
 * theme-aware logo. The row is always there, so the logo sits at the same height on every screen
 * whether it has controls or not.
 */
export function BrandHeader({
  start,
  end,
  tagline = false,
}: {
  /** A control at the left of the row, such as Back. */
  start?: ReactNode
  /** A control at the right of the row, such as Sign out. */
  end?: ReactNode
  /** Only sign in and create account show the tagline. */
  tagline?: boolean
}) {
  return (
    <header className={styles.header} data-brand-header="">
      <div className={styles.controls}>
        <div className={styles.controlSlot}>{start}</div>
        <div className={styles.controlSlot}>{end}</div>
      </div>
      <div className={styles.brand}>
        <ProductLogo className={styles.logo} themeAware />
        {tagline && <p className={styles.tagline}>{BRAND_TAGLINE}</p>}
      </div>
    </header>
  )
}
