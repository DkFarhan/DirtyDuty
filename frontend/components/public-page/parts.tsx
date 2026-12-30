/* eslint-disable @next/next/no-html-link-for-pages -- normal page loads on purpose: the server decides what "/" shows */
import { LogoMark } from "@/components/landing/v8/logo"
import styles from "./public-page.module.css"

export type Question = { question: string; answer: string }

/** The header of the pages for one kind of home. */
export function PageHeader() {
  return (
    <header className={styles.nav}>
      <a href="/">
        <LogoMark className={styles.mark} id="nav-mark" />
        DirtyDuty
      </a>
      <div>
        <a className={styles.signIn} href="/login">
          Sign in
        </a>
        <a className={styles.start} href="/join">
          Get started
        </a>
      </div>
    </header>
  )
}

/** The way in, with what it costs. */
export function Start({ children }: { children: string }) {
  return (
    <div className={styles.act}>
      <a className={styles.button} href="/join">
        {children}
      </a>
      <span className={styles.free}>Free. No app store needed.</span>
    </div>
  )
}

export function Questions({ questions }: { questions: Question[] }) {
  return (
    <div className={styles.questions}>
      {questions.map(({ question, answer }, index) => (
        <details key={question} open={index === 0}>
          <summary>{question}</summary>
          <p>{answer}</p>
        </details>
      ))}
    </div>
  )
}

/** Its place and size are the page's own ({@link className}). */
export function PlayPause({
  playing,
  onClick,
  className,
}: {
  playing: boolean
  onClick: () => void
  className: string
}) {
  return (
    <button
      aria-label={playing ? "Pause" : "Play"}
      className={`${styles.halt} ${className}`}
      onClick={(event) => {
        event.stopPropagation()
        onClick()
      }}
      type="button"
    >
      <svg aria-hidden="true" height="14" viewBox="0 0 14 14" width="14">
        <path d={playing ? "M2 1h4v12H2zM8 1h4v12H8z" : "M3 1l10 6-10 6z"} fill="currentColor" />
      </svg>
    </button>
  )
}
