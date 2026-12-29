import { apiUrl } from "@/lib/auth/api"

export type HelpReason = "UNCLEAR" | "WRONG" | "NOT_IT"
type HelpVoteValue = "YES" | "NO" | HelpReason

const key = (part: "vote" | "reason", answer: string) => `dd.help.${part}.${answer}`

/** How far this visit got with an answer's question: "yes", "why" (a No without a reason) or "no". */
export function votedOn(answer: string): "yes" | "why" | "no" | null {
  try {
    const vote = sessionStorage.getItem(key("vote", answer))
    if (vote === "YES") return "yes"
    if (vote !== "NO") return null
    return sessionStorage.getItem(key("reason", answer)) ? "no" : "why"
  } catch {
    return null
  }
}

/**
 * Adds one to a day's total for an answer: no account, no cookie, nothing about who voted. One vote
 * per answer and visit (and one reason after a No); the page says thank you even if this fails.
 */
export function voteOnAnswer(answer: string, vote: HelpVoteValue) {
  const stored = key(vote === "YES" || vote === "NO" ? "vote" : "reason", answer)
  try {
    if (sessionStorage.getItem(stored)) return
    sessionStorage.setItem(stored, vote)
  } catch {
    // No storage: the page itself offers each button once.
  }
  try {
    void fetch(apiUrl("/api/help-votes"), {
      method: "POST",
      keepalive: true,
      credentials: "omit",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ answer, vote }),
    }).catch(() => undefined)
  } catch {
    // Counting never gets in the way of reading.
  }
}
