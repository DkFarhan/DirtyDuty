import { Bars } from "@/components/public-page/bars"
import { PageHeader, Questions, Start } from "@/components/public-page/parts"
import shared from "@/components/public-page/public-page.module.css"
import { Visit } from "@/components/public-page/visit"
import { SiteFooter } from "@/components/site-footer/site-footer"
import { QUESTIONS } from "./content"
import { Couch } from "./couch"
import styles from "./couples.module.css"
import { SharedList } from "./shared-list"
import { ThreeWords } from "./three-words"

/** The public page for couples. Only the couch, the list and the three words need JavaScript. */
export function CouplesPage() {
  return (
    <>
      <div className={`${shared.page} ${styles.page}`}>
        <PageHeader />
        <main>
          <Couch>
            <div className={styles.start}>
              <Start>Start your home</Start>
            </div>
          </Couch>
          <SharedList>“Did you get the milk?” is a list now.</SharedList>
          <ThreeWords />
          <section className={styles.close} data-bar="">
            <div className={styles.wrap}>
              <div>
                <h2>Your seat’s free.</h2>
                <div className={styles.start}>
                  <Start>Start your home</Start>
                </div>
              </div>
              <Questions questions={QUESTIONS} />
            </div>
          </section>
        </main>
        <Visit />
      </div>
      <SiteFooter address="/couples" column={styles.wrap} />
      <Bars first={{ top: "#ffcfae", bottom: "#ff9d74" }} />
    </>
  )
}
