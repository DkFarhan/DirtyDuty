"use client"

import { useId, useRef } from "react"
import { createPortal } from "react-dom"
import { stickerKind, stickerName } from "@/lib/progress/thanks"
import { initialOf } from "@/lib/progress/view-model"
import { cn } from "@/lib/utils"
import { ShinyButton } from "../shiny-button"
import { Sticker } from "../sticker"
import { useMomentDialog } from "../moments/use-moment-dialog"
import styles from "./sticker-sheet.module.css"
import { OVERLAY_TINTS } from "@/lib/progress/status-bar-tint"
import { useBackCloses } from "@/components/chore-sync/use-back-closes"

export type StickerSheetProps = {
  theme: "light" | "dark"
  recipientName: string
  /** The recipient's face colours (top-left to bottom-right). */
  face: readonly [string, string]
  /** "Washroom, done today on time". */
  detail: string
  setName: string
  /** The set's four sticker keys. */
  stickers: string[]
  selected: string
  onSelect: (key: string) => void
  onSend: () => void
  onClose: () => void
  /** The send was tapped: the chosen sticker pops and the sheet fades out. */
  sent?: boolean
  /** Within the app the background is made inert; previews pass "" to skip that. */
  inertSelector?: string
  /** Previews render in place instead of in a portal. */
  inline?: boolean
}

function firstName(name: string) {
  return name.trim().split(/\s+/)[0] || name
}

/**
 * Thanks sticker sheet (Figma 486:6 dark, 494:152 light): a bottom sheet over the blurred screen
 * with the recipient, the room's four stickers and one mint Send button.
 */
export function StickerSheet({
  theme,
  recipientName,
  face,
  detail,
  setName,
  stickers,
  selected,
  onSelect,
  onSend,
  onClose,
  sent = false,
  inertSelector,
  inline = false,
}: StickerSheetProps) {
  const ref = useRef<HTMLDivElement>(null)
  const titleId = useId()
  const pickId = useId()
  // An inline preview (ThanksPreview) is not a dialog over a screen: it takes no history entry.
  useBackCloses(!inline, onClose)
  useMomentDialog(ref, onClose, { inertSelector, tint: OVERLAY_TINTS.sheet })
  const name = firstName(recipientName)

  const sheet = (
    <div
      className={cn(
        styles.layer,
        theme === "dark" ? styles.dark : styles.light,
        inline && styles.inline,
        sent && styles.sent,
      )}
      data-pg-motion=""
    >
      {/* Pointer dismissal only: the handle and Escape cover keyboards. */}
      <div aria-hidden="true" className={styles.backdrop} onClick={onClose} />
      <div
        aria-labelledby={titleId}
        aria-modal="true"
        className={styles.sheet}
        data-pg-motion=""
        ref={ref}
        role="dialog"
        tabIndex={-1}
      >
        <button aria-label="Close" className={styles.handle} onClick={onClose} type="button">
          <span aria-hidden="true" />
        </button>
        <div className={styles.header}>
          <span
            aria-hidden="true"
            className={styles.avatar}
            style={{ background: `linear-gradient(135deg, ${face[0]}, ${face[1]})` }}
          >
            {initialOf(recipientName || "?")}
          </span>
          <div>
            <h2 className={styles.title} id={titleId}>
              Thank {name}
            </h2>
            <p className={styles.detail}>{detail}</p>
          </div>
        </div>
        <div className={styles.pickRow}>
          <span className={styles.pick} id={pickId}>
            Pick a sticker
          </span>
          <span className={styles.setName}>{setName}</span>
        </div>
        <div aria-labelledby={pickId} className={styles.tiles} role="radiogroup">
          {stickers.map((key) => {
            const isSelected = key === selected
            return (
              <button
                aria-checked={isSelected}
                className={cn(styles.tile, isSelected && styles.selected)}
                key={key}
                onClick={() => onSelect(key)}
                role="radio"
                type="button"
              >
                <span
                  className={cn(styles.art, isSelected && sent && styles.pop)}
                  data-pg-motion={isSelected && sent ? "" : undefined}
                >
                  <Sticker kind={stickerKind(key)} label="" size={52} />
                </span>
                <span className={styles.label}>{stickerName(key)}</span>
              </button>
            )
          })}
        </div>
        <p className={styles.note}>
          One thanks per chore. {name} gets one grouped notification a day.
        </p>
        <ShinyButton className={styles.send} disabled={sent} fullWidth onClick={onSend}>
          Send {stickerName(selected)}
        </ShinyButton>
      </div>
    </div>
  )
  return inline || typeof document === "undefined" ? sheet : createPortal(sheet, document.body)
}
