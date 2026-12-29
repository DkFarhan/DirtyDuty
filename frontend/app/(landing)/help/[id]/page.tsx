/* eslint-disable @next/next/no-html-link-for-pages -- normal page loads on purpose: see HelpPage */
import type { Metadata } from "next"
import { headers } from "next/headers"
import { notFound } from "next/navigation"
import { getSupportEmail } from "@/components/chore-sync/support-message"
import { HelpGuide } from "@/components/help/help-guide"
import { HelpHeader, HelpPage, HelpText } from "@/components/help/help-page"
import { HelpScreen } from "@/components/help/help-screen"
import { HelpVote } from "@/components/help/help-vote"
import styles from "@/components/help/help.module.css"
import { helpAnswer, helpAnswers, helpText, helpTopic } from "@/lib/help/answers"
import { helpMetadata } from "@/lib/help/metadata"
import { helpPicture, stepPictures } from "@/lib/help/pictures"
import { SITE_URL } from "@/lib/site"

type Props = { params: Promise<{ id: string }> }

export async function generateMetadata({ params }: Props): Promise<Metadata> {
  const answer = helpAnswer((await params).id)
  if (!answer) return {}
  return helpMetadata(
    `/help/${answer.id}`,
    answer.question,
    helpText(answer.answer, getSupportEmail()),
  )
}

export default async function HelpAnswerPage({ params }: Props) {
  const answer = helpAnswer((await params).id)
  // proxy.ts already sends unknown ones to the app's own "Page not found".
  if (!answer) notFound()

  const nonce = (await headers()).get("x-nonce") ?? undefined
  const topic = helpTopic(answer.topic)
  const lit = stepPictures(answer)
  const still = lit ? null : helpPicture(answer.picture)
  const others = helpAnswers.filter((other) => other.topic === topic.id && other !== answer)
  /** The way here, exactly as the page shows it above the question. */
  const breadcrumb = {
    "@context": "https://schema.org",
    "@type": "BreadcrumbList",
    itemListElement: [
      { "@type": "ListItem", position: 1, name: "Help", item: `${SITE_URL}/help` },
      {
        "@type": "ListItem",
        position: 2,
        name: topic.name,
        item: `${SITE_URL}/help#${topic.id}`,
      },
      { "@type": "ListItem", position: 3, name: answer.question },
    ],
  }

  return (
    <HelpPage address={`/help/${answer.id}`}>
      <script
        dangerouslySetInnerHTML={{ __html: JSON.stringify(breadcrumb).replace(/</g, "\\u003c") }}
        nonce={nonce}
        suppressHydrationWarning
        type="application/ld+json"
      />
      <div className={lit || still ? styles.withPhone : styles.nophone}>
        <div className={styles.band}>
          <HelpHeader search />
          <div className={styles.wrap}>
            <nav aria-label="Breadcrumb" className={styles.crumb}>
              <a href="/help">Help</a>
              <i aria-hidden="true">/</i>
              <a href={`/help#${topic.id}`}>{topic.name}</a>
            </nav>
            <h1>{answer.question}</h1>
            <p className={styles.short}>
              <HelpText text={answer.answer} />
            </p>
          </div>
        </div>
        <main className={`${styles.wrap} ${styles.main} ${still ? styles.still : ""}`}>
          <div className={styles.text}>
            {lit && (
              <HelpGuide
                steps={lit.map((picture, index) => ({
                  ...picture,
                  text: answer.steps![index].text,
                }))}
              />
            )}
            {!lit && answer.steps && (
              <ol className={styles.steps}>
                {answer.steps.map((step, at) => (
                  <li key={at}>
                    <div className={styles.step}>
                      <span>{step.text}</span>
                    </div>
                  </li>
                ))}
              </ol>
            )}
            {answer.list && (
              <dl className={styles.list}>
                {answer.list.map((row) => (
                  <div key={row.term}>
                    <dt>{row.term}</dt>
                    <dd>{row.text}</dd>
                  </div>
                ))}
              </dl>
            )}
            {answer.goodToKnow && (
              <section aria-labelledby="good-to-know" className={styles.know}>
                <h2 id="good-to-know">Good to know</h2>
                <ul>
                  {answer.goodToKnow.map((note) => (
                    <li key={note}>{note}</li>
                  ))}
                </ul>
              </section>
            )}
            <HelpVote answer={answer.id} email={getSupportEmail()} />
          </div>
          {still && (
            <div className={styles.guide}>
              <div className={styles.stick}>
                <HelpScreen alt="The app screen this is about" picture={still} />
              </div>
            </div>
          )}
        </main>
        <section aria-labelledby="more-answers" className={`${styles.wrap} ${styles.more}`}>
          <h2 id="more-answers">
            More on {topic.name.replace(/^\w+/, (word) => word.toLowerCase())}
          </h2>
          <ul>
            {others.map((other) => (
              <li key={other.id}>
                <a href={`/help/${other.id}`}>{other.question}</a>
              </li>
            ))}
          </ul>
        </section>
      </div>
    </HelpPage>
  )
}
