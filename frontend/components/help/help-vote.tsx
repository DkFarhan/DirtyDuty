"use client"

import { useRef, useState } from "react"
import { voteOnAnswer, type HelpReason } from "@/lib/help/vote"
import styles from "./help.module.css"

const REASONS: { vote: HelpReason; label: string }[] = [
  { vote: "UNCLEAR", label: "It’s unclear" },
  { vote: "WRONG", label: "It’s wrong" },
  { vote: "NOT_IT", label: "Not what I was looking for" },
]

/** "Was this helpful?": a No counts at once, and its reason is counted on top. */
export function HelpVote({ answer, email }: { answer: string; email: string | null }) {
  const [state, setState] = useState<"ask" | "yes" | "why" | "no">("ask")
  const line = useRef<HTMLParagraphElement>(null)

  const go = (next: "yes" | "why" | "no") => {
    setState(next)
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
