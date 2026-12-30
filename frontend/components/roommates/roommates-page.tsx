import { PageHeader, Questions, Start } from "@/components/public-page/parts"
import shared from "@/components/public-page/public-page.module.css"
import { Visit } from "@/components/public-page/visit"
import { SiteFooter } from "@/components/site-footer/site-footer"
import { QUESTIONS } from "./content"
import { Fridge } from "./fridge"
import { OnePhone } from "./one-phone"
import styles from "./roommates.module.css"

/** The public page for roommates. Only the fridge and the one phone need JavaScript. */
export function RoommatesPage() {
  return (
    <>
      <div className={`${shared.page} ${styles.page}`}>
        <PageHeader />
        <main>
          <Fridge>
            <p className={styles.lead}>
              The chore app for roommates. It knows whose turn it is and does the reminding, so you
              never have to write one of these again.
            </p>
            <Start>Start your house</Start>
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
                <Start>Start your house</Start>
              </div>
              <Questions questions={QUESTIONS} />
            </div>
          </section>
        </main>
        <Visit />
      </div>
      <SiteFooter address="/roommates" column={styles.wrap} />
    </>
  )
}
