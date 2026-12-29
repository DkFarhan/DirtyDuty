/* eslint-disable @next/next/no-img-element -- images are unoptimized here, and these are webp */
import type { CSSProperties, ReactNode } from "react"
import type { HelpPicture } from "@/lib/help/pictures"
import styles from "./help.module.css"

/** A phone with one screen of the app. Where only a part fits, it is the part around the ring. */
export function HelpScreen({
  picture,
  before = null,
  alt,
  children,
}: {
  picture: HelpPicture
  /** The picture shown until now: it stays underneath while the new one fades in. */
  before?: string | null
  alt: string
  children?: ReactNode
}) {
  return (
    <div
      className={styles.screen}
      style={{ "--at": (picture.ring?.y ?? 0) / 100 } as CSSProperties}
    >
      <div className={styles.full}>
        {before && <img alt="" decoding="sync" src={before} />}
        <img
          alt={alt}
          className={before ? styles.fresh : undefined}
          decoding={before ? "sync" : undefined}
          height={1704}
          key={picture.src}
          src={picture.src}
          width={786}
        />
        {children}
      </div>
    </div>
  )
}
