import { Bars } from "@/components/public-page/bars"
import { PageHeader, Questions, Start } from "@/components/public-page/parts"
import shared from "@/components/public-page/public-page.module.css"
import { Visit } from "@/components/public-page/visit"
import { SiteFooter } from "@/components/site-footer/site-footer"
import { QUESTIONS } from "./content"
import { Evening } from "./evening"
import styles from "./families.module.css"
import { Kitchen } from "./kitchen"
import { Week } from "./week"

/** The public page for families with teens. Only the kitchen, the evening and the week need JavaScript. */
export function FamiliesPage() {
  return (
    <>
      <div className={`${shared.page} ${styles.page}`}>
        <PageHeader />
        <main>
          <Kitchen>
            <div className={styles.start}>
              <Start>Start your home</Start>
            </div>
          </Kitchen>
          <Evening />
          <Week />
          <section className={styles.close} data-bar="">
            <div className={styles.wrap}>
              <div>
                <h2>Make it somebody.</h2>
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
      <SiteFooter address="/families" column={styles.wrap} />
      <Bars first={{ top: "#ffd84d", bottom: "#ffd84d" }} />
    </>
  )
}
