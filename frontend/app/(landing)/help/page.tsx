import type { Metadata } from "next"
import { getSupportEmail } from "@/components/chore-sync/support-message"
import { HelpFront } from "@/components/help/help-front"
import { HelpHeader, HelpPage, HelpText } from "@/components/help/help-page"
import { HelpSearch } from "@/components/help/help-search"
import styles from "@/components/help/help.module.css"
import {
  helpAnswer,
  helpAnswers,
  helpMessages,
  helpTopic,
  type HelpTopicId,
} from "@/lib/help/answers"
import { helpMetadata } from "@/lib/help/metadata"
import { stepPictures } from "@/lib/help/pictures"

export const metadata: Metadata = helpMetadata(
  "/help",
  "How can we help?",
  "Short answers about DirtyDuty: chores and turns, swaps and away days, points, the Board, notifications, your home and your account.",
)

const COLUMNS: HelpTopicId[][] = [
  ["start", "chores", "away", "progress"],
  ["board", "alerts", "home", "account"],
]

export default function HelpFrontPage() {
  return (
    <HelpPage address="/help">
      <HelpFront />
      <div className={styles.lime}>
        <HelpHeader />
        <div className={`${styles.wrap} ${styles.hero}`}>
          <div className={styles.ask}>
            <h1>
              How can
              <br />
              we help?
            </h1>
            <HelpSearch email={getSupportEmail()} hint="Try “swap” or “streak”" />
          </div>
          <section aria-labelledby="asked-most" className={styles.talk}>
            <h2 id="asked-most">Asked the most. Tap one for the answer.</h2>
            {helpMessages.map((message, index) => {
              const answer = helpAnswer(message.answer)!
              return (
                <details
                  className={`${styles.line} ${["", styles.right, styles.dark][index % 3]}`}
                  key={message.answer}
                  name="asked-most"
                >
                  <summary>
                    <span>
                      <small>{message.name}</small>
                      {message.text}
                    </span>
                    <i aria-hidden="true" />
                  </summary>
                  <div className={styles.reply}>
                    <small>DirtyDuty</small>
                    <p>
                      <HelpText text={answer.answer} />
                    </p>
                    {answer.steps && (
                      <ol>
                        {answer.steps.map((step, at) => (
                          <li key={at}>{step.text}</li>
                        ))}
                      </ol>
                    )}
                    <a href={`/help/${answer.id}`}>
                      {stepPictures(answer) || answer.picture
                        ? "See it with a picture"
                        : "Read more about this"}
                    </a>
                  </div>
                </details>
              )
            })}
          </section>
        </div>
      </div>
      <main className={styles.wrap}>
        <h2 className={styles.pick}>Or pick a topic.</h2>
        <div className={styles.topics}>
          {COLUMNS.map((column) => (
            <div key={column[0]}>
              {column.map((id) => (
                <details className={styles.topic} id={id} key={id} name="topic">
                  <summary>
                    <h3>{helpTopic(id).name}</h3>
                    <i aria-hidden="true" />
                  </summary>
                  <ul className={styles.questions}>
                    {helpAnswers
                      .filter((answer) => answer.topic === id)
                      .map((answer) => (
                        <li key={answer.id}>
                          <a href={`/help/${answer.id}`}>{answer.question}</a>
                        </li>
                      ))}
                  </ul>
                </details>
              ))}
            </div>
          ))}
        </div>
      </main>
    </HelpPage>
  )
}
