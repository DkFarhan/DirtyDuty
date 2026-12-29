"use client"

import { useRef, useState, useSyncExternalStore } from "react"
import { votedOn, voteOnAnswer, type HelpReason } from "@/lib/help/vote"
import styles from "./help.module.css"

const REASONS: { vote: HelpReason; label: string }[] = [
  { vote: "UNCLEAR", label: "It’s unclear" },
  { vote: "WRONG", label: "It’s wrong" },
  { vote: "NOT_IT", label: "Not what I was looking for" },
]

const never = () => () => undefined

/** "Was this helpful?": a No counts at once, and its reason is counted on top. */
export function HelpVote({ answer, email }: { answer: string; email: string | null }) {
  const [tapped, setTapped] = useState<"yes" | "why" | "no" | null>(null)
  // Someone who comes back to an answer goes on where they were, and can't vote twice.
  const before = useSyncExternalStore(
    never,
    () => votedOn(answer),
    () => null,
  )
  const state = tapped ?? before ?? "ask"
  const line = useRef<HTMLParagraphElement>(null)

  const go = (next: "yes" | "why" | "no") => {
    setTapped(next)
    // The button just tapped is gone: go on from the line that answers it.
    requestAnimationFrame(() => line.current?.focus())
  }

  return (
    <div className={styles.was}>
      <p ref={line} tabIndex={-1}>
        {state === "ask" && "Was this helpful?"}
        {state === "yes" && "Good. Thank you."}
        {state === "why" && "Sorry. What was wrong?"}
        {state === "no" && (
          <>
            Thank you, that helps us fix it.
            {email && (
              <>
                {" "}
                Still stuck? <a href={`mailto:${email}`}>{email}</a>
              </>
            )}
          </>
        )}
      </p>
      {state === "ask" && (
        <>
          <button
            onClick={() => {
              voteOnAnswer(answer, "YES")
              go("yes")
            }}
            type="button"
          >
            Yes
          </button>
          <button
            onClick={() => {
              voteOnAnswer(answer, "NO")
              go("why")
            }}
            type="button"
          >
            No
          </button>
        </>
      )}
      {state === "why" &&
        REASONS.map(({ vote, label }) => (
          <button
            key={vote}
            onClick={() => {
              voteOnAnswer(answer, vote)
              go("no")
            }}
            type="button"
          >
            {label}
          </button>
        ))}
    </div>
  )
}
