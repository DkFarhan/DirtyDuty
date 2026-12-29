import { helpAnswers, helpTopics, type HelpAnswer } from "./answers"

const SMALL_WORDS = new Set(
  "how do the my is to can what and in it of for did me we why are".split(" "),
)
const MOST = 6

/** Answers for what someone typed, best first. Runs where it is called: nothing is sent anywhere. */
export function searchHelp(text: string, most = MOST): HelpAnswer[] {
  const words = text
    .toLowerCase()
    .replace(/[^\p{L}\p{N}\s]/gu, " ")
    .split(/\s+/)
    .filter((word) => word.length > 1 && !SMALL_WORDS.has(word))
    .map((word) => (word.length > 4 ? word.replace(/(ing|ed|es|s)$/, "") : word))
  if (words.length === 0) return []
  return helpAnswers
    .map((answer) => {
      const topic = helpTopics.find(({ id }) => id === answer.topic)!.name
      const question = answer.question.toLowerCase()
      const extra = `${answer.searchWords} ${topic}`.toLowerCase()
      const rest = [
        answer.answer,
        ...(answer.steps ?? []).map((step) => step.text),
        ...(answer.list ?? []).map((row) => `${row.term} ${row.text}`),
        ...(answer.goodToKnow ?? []),
      ]
        .join(" ")
        .toLowerCase()
      const score = words.reduce(
        (sum, word) =>
          sum +
          (question.includes(word) ? 5 : extra.includes(word) ? 4 : rest.includes(word) ? 1 : 0),
        0,
      )
      return { answer, score }
    })
    .filter(({ score }) => score > 0)
    .sort((a, b) => b.score - a.score)
    .slice(0, most)
    .map(({ answer }) => answer)
}
