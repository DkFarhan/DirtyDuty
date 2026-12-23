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
            {freshInitials(face.userId ? initialsFor?.(face.userId) : null, face.initial)}
          </span>
        )
      })}
      {people.more > 0 && <span className={styles.badge}>+{people.more}</span>}
    </span>
  )
}

/**
 * The household's initials for a face, unless they no longer match its own fresh initial (a
 * rename since the member list was read): then the face's own letter.
 */
export function freshInitials(cached: string | null | undefined, initial: string) {
  if (!cached) return initial
  const first = Array.from(cached)[0] ?? ""
  return first.toUpperCase() === Array.from(initial)[0]?.toUpperCase() ? cached : initial
}
