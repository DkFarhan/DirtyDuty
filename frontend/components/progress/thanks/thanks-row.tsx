"use client"

import { Heart } from "lucide-react"
import { useProgress } from "@/lib/progress/progress-context"
import { useThanks } from "@/lib/progress/thanks-context"
import {
  stickerKind,
  stickerName,
  thankedYouLine,
  thanksState,
  type ThanksSummary,
} from "@/lib/progress/thanks"
import { faceFor, initialOf } from "@/lib/progress/view-model"
import { cn } from "@/lib/utils"
import { Sticker } from "../sticker"
import styles from "./thanks-row.module.css"

export type ThanksRowProps = {
  /** The card's summary from the server; nothing renders without one (Progress off). */
  summary: ThanksSummary | null | undefined
  /** "Washroom, done today on time", for the sheet. */
  detail: string
  className?: string
  /**
   * "row" (default): its own row under the card's buttons. "inline": a compact pill at the end of
   * a When-needed job's "Last done … by …" line, which it belongs to. "completed": the inline pill
   * at the end of a My Chores Completed row (Figma 550:1033): "Thanked" without the sticker, and
   * thanks received as the sticker chip alone (the row says who in its own line).
   */
  variant?: "row" | "inline" | "completed"
}

function firstName(name: string) {
  return name.trim().split(/\s+/)[0] || name
}

/**
 * Thanks on a finished chore or fixed problem (Figma 486:166): the "Thank Sam" button, the quiet
 * "Thanked" state with the viewer's sticker, or, on the recipient's own card, the faces of
 * everyone who thanked them and the sticker sent most.
 */
export function ThanksRow({
  summary: fromServer,
  detail,
  className,
  variant = "row",
}: ThanksRowProps) {
  const thanks = useThanks()
  const { colorFor } = useProgress()
  const summary = thanks.resolve(fromServer)
  const state = thanksState(summary, thanks.viewerId)
  const error = summary ? thanks.errorFor(summary) : null
  if (!summary || (!state && !error)) return null

  if (variant === "inline" || variant === "completed") {
    const completed = variant === "completed"
    return (
      <div className={cn(styles.inline, className)} data-thanks={state ?? "error"}>
        {state === "button" && summary.recipient && (
          <button
            aria-label={`Thank ${firstName(summary.recipient.displayName)}`}
            className={styles.pill}
            data-pg-motion=""
            onClick={() => thanks.open({ summary, detail })}
            type="button"
          >
            <Heart aria-hidden="true" className={styles.heart} size={13} strokeWidth={2.2} />
            Thank
          </button>
        )}
        {state === "thanked" && summary.viewerSticker && (
          <span className={styles.pillQuiet}>
            <Heart aria-hidden="true" className={styles.heart} size={13} strokeWidth={2.2} />
            <span>
              Thanked<span className={styles.srOnly}>, {stickerName(summary.viewerSticker)}</span>
            </span>
            {!completed && <Sticker kind={stickerKind(summary.viewerSticker)} label="" size={16} />}
          </span>
        )}
        {state === "received" && (
          <span className={styles.receivedInline}>
            {/* Completed rows already show who thanked you in their own visible line. */}
            {!completed && <span className={styles.srOnly}>{thankedYouLine(summary)}</span>}
            {!completed && (
              <span aria-hidden="true" className={styles.faces}>
                {summary.senders.slice(0, 3).map((sender) => {
                  const [from, to] = faceFor(colorFor(sender.userId))
                  return (
                    <span
                      className={cn(styles.face, styles.faceSmall)}
                      key={sender.userId}
                      style={{ background: `linear-gradient(135deg, ${from}, ${to})` }}
                    >
                      {initialOf(sender.displayName)}
                    </span>
                  )
                })}
              </span>
            )}
            {summary.topSticker && (
              <span
                aria-label={`${stickerName(summary.topSticker.key)} ×${summary.topSticker.count}`}
                className={cn(styles.chip, styles.chipSmall)}
                data-completed={completed || undefined}
                role="img"
              >
                <Sticker
                  kind={stickerKind(summary.topSticker.key)}
                  label=""
                  size={completed ? 20 : 16}
                />
                <span aria-hidden="true">×{summary.topSticker.count}</span>
              </span>
            )}
          </span>
        )}
        {error && (
          <p className={styles.error} role="alert">
            {error}
          </p>
        )}
      </div>
    )
  }

  return (
    <div className={cn(styles.row, className)} data-thanks={state ?? "error"}>
      {state === "button" && summary.recipient && (
        <button
          className={styles.button}
          data-pg-motion=""
          onClick={() => thanks.open({ summary, detail })}
          type="button"
        >
          <Heart aria-hidden="true" className={styles.heart} size={15} strokeWidth={2.2} />
          Thank {firstName(summary.recipient.displayName)}
        </button>
      )}
      {state === "thanked" && summary.viewerSticker && (
        <p className={styles.thanked}>
          <Sticker kind={stickerKind(summary.viewerSticker)} label="" size={20} />
          <span>
            Thanked<span className={styles.srOnly}>, {stickerName(summary.viewerSticker)}</span>
          </span>
        </p>
      )}
      {state === "received" && (
        <>
          <span aria-hidden="true" className={styles.faces}>
            {summary.senders.slice(0, 3).map((sender) => {
              const [from, to] = faceFor(colorFor(sender.userId))
              return (
                <span
                  className={styles.face}
                  key={sender.userId}
                  style={{ background: `linear-gradient(135deg, ${from}, ${to})` }}
                >
                  {initialOf(sender.displayName)}
                </span>
              )
            })}
          </span>
          <span className={styles.names}>{thankedYouLine(summary)}</span>
          {summary.topSticker && (
            <span
              className={styles.chip}
              aria-label={`${stickerName(summary.topSticker.key)} ×${summary.topSticker.count}`}
            >
              <Sticker kind={stickerKind(summary.topSticker.key)} label="" size={20} />
              <span aria-hidden="true">×{summary.topSticker.count}</span>
            </span>
          )}
        </>
      )}
      {error && (
        <p className={styles.error} role="alert">
          {error}
        </p>
      )}
    </div>
  )
}
