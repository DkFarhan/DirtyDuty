/* eslint-disable @next/next/no-html-link-for-pages -- normal page loads on purpose: the server decides what "/" shows */
import { LogoMark } from "@/components/landing/v8/logo"
import { SiteFooter } from "@/components/site-footer/site-footer"
import { QUESTIONS } from "./content"
import { Fridge } from "./fridge"
import { OnePhone } from "./one-phone"
import styles from "./roommates.module.css"
import { Visit } from "./visit"

/** The public page for roommates. Only the fridge and the one phone need JavaScript. */
export function RoommatesPage() {
  return (
    <>
      <div className={styles.page}>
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
        <main>
          <Fridge>
            <p className={styles.lead}>
              The chore app for roommates. It knows whose turn it is and does the reminding, so you
              never have to write one of these again.
            </p>
            <StartYourHouse />
          </Fridge>
          <section className={styles.can}>
            <div className={styles.wrap}>
              <h2>
                <span>Three things</span> <span>a fridge note can’t do.</span>
              </h2>
            </div>
            <OnePhone />
          </section>
          <section className={styles.close}>
            <div className={styles.wrap}>
              <div>
                <h2>Give the magnets a rest.</h2>
                <StartYourHouse />
              </div>
              <div>
                {QUESTIONS.map(({ question, answer }, index) => (
                  <details key={question} open={index === 0}>
                    <summary>{question}</summary>
                    <p>{answer}</p>
                  </details>
                ))}
              </div>
            </div>
          </section>
        </main>
        <Visit />
      </div>
      <SiteFooter address="/roommates" column={styles.wrap} />
    </>
  )
}

function StartYourHouse() {
  return (
    <div className={styles.act}>
      <a className={styles.button} href="/join">
        Start your house
      </a>
      <span className={styles.free}>Free. No app store needed.</span>
    </div>
  )
}
