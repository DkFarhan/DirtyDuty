import { apiUrl } from "@/lib/auth/api"

export type HelpReason = "UNCLEAR" | "WRONG" | "NOT_IT"
type HelpVoteValue = "YES" | "NO" | HelpReason

/**
 * Adds one to a day's total for an answer: no account, no cookie, nothing about who voted. One vote
 * per answer and visit (and one reason after a No); the page says thank you even if this fails.
 */
export function voteOnAnswer(answer: string, vote: HelpVoteValue) {
  const key = `dd.help.${vote === "YES" || vote === "NO" ? "vote" : "reason"}.${answer}`
  try {
    if (sessionStorage.getItem(key)) return
    sessionStorage.setItem(key, "1")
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
