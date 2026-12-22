"use client"

import { useProgress } from "@/lib/progress/progress-context"
import { faceFor } from "@/lib/progress/view-model"
import type { HomeFaces } from "./home-today"
import styles from "./avatar-cluster.module.css"

/**
 * Whose a chore is, as faces in the member colours (as on Progress and Thanks; neutral while
 * Progress loads or is off): one face, two overlapping, and a "+N" badge for three or more.
 */
export function AvatarCluster({ people, size }: { people: HomeFaces; size: 32 | 38 }) {
  const { colorFor, initialsFor } = useProgress()
  return (
    <span
      aria-hidden="true"
      className={styles.cluster}
      data-count={people.faces.length}
      data-size={size}
    >
      {people.faces.map((face, index) => {
        const [from, to] = faceFor(face.userId ? colorFor(face.userId) : "neutral")
        return (
          <span
            className={styles.face}
            key={`${face.userId ?? "none"}-${index}`}
            style={{ backgroundImage: `linear-gradient(135deg, ${from}, ${to})` }}
          >
            {(face.userId && initialsFor?.(face.userId)) || face.initial}
          </span>
        )
      })}
      {people.more > 0 && <span className={styles.badge}>+{people.more}</span>}
    </span>
  )
}
