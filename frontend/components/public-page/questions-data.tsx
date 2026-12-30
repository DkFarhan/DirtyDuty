import { headers } from "next/headers"
import type { Question } from "./parts"

/** For search engines: the questions exactly as the page shows them. */
export async function QuestionsData({ questions }: { questions: Question[] }) {
  const nonce = (await headers()).get("x-nonce") ?? undefined
  const data = {
    "@context": "https://schema.org",
    "@type": "FAQPage",
    mainEntity: questions.map(({ question, answer }) => ({
      "@type": "Question",
      name: question,
      acceptedAnswer: { "@type": "Answer", text: answer },
    })),
  }
  return (
    <script
      dangerouslySetInnerHTML={{ __html: JSON.stringify(data).replace(/</g, "\\u003c") }}
      nonce={nonce}
      suppressHydrationWarning
      type="application/ld+json"
    />
  )
}
