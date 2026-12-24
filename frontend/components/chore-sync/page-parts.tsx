"use client"

import {
  useId,
  useRef,
  useState,
  type ComponentType,
  type PointerEvent,
  type ReactNode,
} from "react"
import { createPortal } from "react-dom"
import { CircleAlert, X } from "lucide-react"
import type { Theme } from "@/components/theme/theme-provider"
import { SubScreenBackButton, subScreenTitleClass } from "./sub-screen-header"
import { useBackCloses } from "./use-back-closes"
import { useDialogFocus } from "./use-dialog-focus"
import styles from "./page-parts.module.css"

export type ResolvedTheme = Exclude<Theme, "system">
type Glyph = ComponentType<{ "aria-hidden"?: "true"; size?: number; strokeWidth?: number }>

export function themeClass(theme: ResolvedTheme) {
  return theme === "dark" ? styles.dark : styles.light
}

export function SubPage({
  theme,
  eyebrow,
  title,
  subtitle,
  onBack,
  action,
  children,
}: {
  theme: ResolvedTheme
  eyebrow: string
  title: string
  subtitle?: string
  onBack: () => void
  action?: ReactNode
  children: ReactNode
}) {
  return (
    <div className={`${styles.page} ${themeClass(theme)}`}>
      <header className={styles.header}>
        <SubScreenBackButton className={styles.tile} onClick={onBack} />
        <div className={styles.titles}>
          <p className={styles.eyebrow}>{eyebrow}</p>
          <h1 className={`${subScreenTitleClass} ${styles.title}`}>{title}</h1>
          {subtitle && <p className={styles.subtitle}>{subtitle}</p>}
        </div>
        {action}
      </header>
      <main className={styles.main}>{children}</main>
    </div>
  )
}

/** A card with a symbol, a heading and a line: nothing new, or couldn't load. */
export function NoticeCard({
  icon: Icon,
  title,
  text,
  onRetry,
  action,
  roomy = false,
}: {
  icon: Glyph
  title: string
  text: string
  /** Present when it is an error: shows "Try again". */
  onRetry?: () => void
  /** What to do about it when it isn't an error. */
  action?: { label: string; onClick: () => void }
  roomy?: boolean
}) {
  return (
    <section
      className={styles.notice}
      data-roomy={roomy || undefined}
      role={onRetry ? "alert" : undefined}
    >
      <span className={styles.symbol} data-error={onRetry ? "true" : undefined}>
        <Icon aria-hidden="true" size={26} strokeWidth={1.66} />
      </span>
      <h2>{title}</h2>
      <p>{text}</p>
      {onRetry && (
        <button className={styles.secondary} onClick={onRetry} type="button">
          Try again
        </button>
      )}
      {action && (
        <button className={styles.secondary} onClick={action.onClick} type="button">
          {action.label}
        </button>
      )}
    </section>
  )
}

/** A tinted message inside a card or above a button, with an optional action. */
export function InlineMessage({
  icon: Icon = CircleAlert,
  tone = "error",
  children,
  action,
}: {
  icon?: Glyph
  tone?: "error" | "info"
  children: ReactNode
  action?: { label: string; onClick: () => void }
}) {
  return (
    <div className={styles.message} data-tone={tone} role={tone === "error" ? "alert" : "status"}>
      <Icon aria-hidden="true" size={18} strokeWidth={2.4} />
      <div>
        <p>{children}</p>
        {action && (
          <button onClick={action.onClick} type="button">
            {action.label}
          </button>
        )}
      </div>
    </div>
  )
}

/** Past this many pixels, dragging the handle down closes the sheet. */
const DRAG_CLOSE_PX = 80

/** A bottom sheet that closes with X, a tap outside, a swipe down, Escape or Back. */
export function BottomSheet({
  theme,
  eyebrow,
  title,
  text,
  onClose,
  children,
}: {
  theme: ResolvedTheme
  eyebrow: string
  title: string
  text?: string
  onClose: () => void
  children: ReactNode
}) {
  const id = useId()
  const dialogRef = useRef<HTMLElement | null>(null)
  const dragStart = useRef<number | null>(null)
  const [drag, setDrag] = useState(0)
  useBackCloses(true, onClose)
  useDialogFocus(dialogRef, true, onClose)

  const onPointerDown = (event: PointerEvent<HTMLElement>) => {
    dragStart.current = event.clientY
    event.currentTarget.setPointerCapture?.(event.pointerId)
  }
  const distance = (event: PointerEvent<HTMLElement>) =>
    dragStart.current === null ? 0 : Math.max(0, event.clientY - dragStart.current)
  const onPointerUp = (event: PointerEvent<HTMLElement>) => {
    const moved = distance(event)
    dragStart.current = null
    setDrag(0)
    if (moved > DRAG_CLOSE_PX) onClose()
  }
  const onPointerCancel = () => {
    dragStart.current = null
    setDrag(0)
  }

  return createPortal(
    <div
      className={`${styles.backdrop} ${themeClass(theme)}`}
      onClick={(event) => {
        if (event.target === event.currentTarget) onClose()
      }}
    >
      <section
        aria-describedby={text ? `${id}-text` : undefined}
        aria-labelledby={`${id}-title`}
        aria-modal="true"
        className={styles.sheet}
        ref={dialogRef}
        role="dialog"
        style={drag > 0 ? { transform: `translateY(${drag}px)` } : undefined}
        tabIndex={-1}
      >
        <div
          aria-hidden="true"
          className={styles.grabber}
          data-testid="sheet-handle"
          onPointerCancel={onPointerCancel}
          onPointerDown={onPointerDown}
          onPointerMove={(event) => setDrag(distance(event))}
          onPointerUp={onPointerUp}
        >
          <span />
        </div>
        <div className={styles.sheetHeading}>
          <div>
            <p className={styles.eyebrow}>{eyebrow}</p>
            <h2 id={`${id}-title`}>{title}</h2>
            {text && (
              <p className={styles.sheetText} id={`${id}-text`}>
                {text}
              </p>
            )}
          </div>
          <button aria-label="Close" className={styles.close} onClick={onClose} type="button">
            <X aria-hidden="true" size={18} strokeWidth={2.4} />
          </button>
        </div>
        {children}
      </section>
    </div>,
    document.body,
  )
}

/** A row still loading: its icon and two lines, as wide as given. */
export function SkeletonRow({ lines: [title, message] }: { lines: number[] }) {
  return (
    <div className={styles.skeletonRow}>
      <span className={styles.skeleton} style={{ width: 38, height: 38, borderRadius: 13 }} />
      <span className={styles.skeletonLines}>
        <span className={styles.skeleton} style={{ width: title, height: 12 }} />
        <span className={styles.skeleton} style={{ width: message, height: 10 }} />
      </span>
    </div>
  )
}
