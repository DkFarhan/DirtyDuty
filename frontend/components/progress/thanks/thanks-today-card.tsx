"use client"

import { stickerKind, todayDetail, todayTitle, type ThanksToday } from "@/lib/progress/thanks"
import { cn } from "@/lib/utils"
import { Sticker } from "../sticker"
import styles from "./thanks-today-card.module.css"

/** Home's "N people thanked you today" card (Figma 486:166); nothing on a day without thanks. */
export function ThanksTodayCard({
  today,
  className,
}: {
  today: ThanksToday | null
  className?: string
}) {
  if (!today || today.count === 0) return null
  const stickers = today.stickers.slice(0, 2)
  return (
    <article className={cn(styles.card, className)} data-pg-motion="">
      <span aria-hidden="true" className={styles.pile}>
        {stickers.map((key, index) => (
          <span className={styles[index === 0 ? "first" : "second"]} key={key}>
            <Sticker kind={stickerKind(key)} label="" size={index === 0 ? 38 : 34} />
          </span>
        ))}
      </span>
      <div className={styles.text}>
        <p className={styles.title}>{todayTitle(today)}</p>
        <p className={styles.detail}>{todayDetail(today)}</p>
      </div>
    </article>
  )
}
