"use client"

import { useId, useRef, type ReactNode } from "react"
import { createPortal } from "react-dom"
import { X } from "lucide-react"
import { useBackCloses } from "../use-back-closes"
import { useDialogFocus } from "../use-dialog-focus"
import styles from "../occurrence-action-sheet.module.css"

export type ScopeOption<T extends string> = {
  value: T
  icon: ReactNode
  title: string
  hint: string
  danger?: boolean
  /** Shown but not choosable; the hint says why. */
  disabled?: boolean
}

/**
 * Which dates of a repeating event an edit or delete applies to (C1): "Just this one", "This and
 * all future"… Built on the chore "More" sheet's shell, so it looks and behaves the same (bottom
 * sheet on phones, Back and Escape close it, focus returns to {@link returnFocusTo}).
 */
export function ScopeSheet<T extends string>({
  eyebrow,
  title,
  subtitle,
  options,
  busy = false,
  theme,
  onChoose,
  onClose,
  returnFocusTo,
}: {
  eyebrow: string
  title: string
  subtitle: string
  options: ScopeOption<T>[]
  busy?: boolean
  theme: "dark" | "light"
  onChoose: (value: T) => void
  onClose: () => void
  returnFocusTo: () => HTMLElement | null
}) {
  const dialogRef = useRef<HTMLElement | null>(null)
  const titleId = `${useId()}-title`
  useBackCloses(true, onClose)
  useDialogFocus(dialogRef, true, onClose, returnFocusTo)

  const sheet = (
    <div
      className={`${styles.backdrop} ${theme === "dark" ? styles.darkTheme : styles.lightTheme}`}
      onClick={(event) => {
        if (event.target === event.currentTarget) onClose()
      }}
      role="presentation"
    >
      <section
        aria-labelledby={titleId}
        aria-modal="true"
        className={styles.sheet}
        ref={dialogRef}
        role="dialog"
        tabIndex={-1}
      >
        <span aria-hidden="true" className={styles.handle} />
        <p className={styles.eyebrow}>{eyebrow}</p>
        <h2 className={styles.title} id={titleId}>
          {title}
        </h2>
        <p className={styles.subtitle}>{subtitle}</p>
        <ul className={styles.menu}>
          {options.map((option) => (
            <li key={option.value}>
              <button
                aria-disabled={option.disabled || busy || undefined}
                className={`${styles.menuItem} ${option.danger ? styles.dangerItem : ""}`}
                data-scope={option.value}
                disabled={option.disabled || busy}
                onClick={() => onChoose(option.value)}
                type="button"
              >
                {option.icon}
                <span className={styles.menuCopy}>
                  <span>{option.title}</span>
                  <span className={styles.menuHint}>{option.hint}</span>
                </span>
              </button>
            </li>
          ))}
        </ul>
        {/* Last in the DOM so focus starts on the first option; it is positioned top right. */}
        <button aria-label="Close" className={styles.close} onClick={onClose} type="button">
          <X aria-hidden="true" size={20} />
        </button>
      </section>
    </div>
  )

  return typeof document === "undefined" ? sheet : createPortal(sheet, document.body)
}
