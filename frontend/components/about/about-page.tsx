/* eslint-disable @next/next/no-html-link-for-pages -- normal page loads on purpose, as in the footer */
import type { CSSProperties } from "react"
import { preload } from "react-dom"
import { getSupportEmail } from "@/components/chore-sync/support-message"
import { Bars } from "@/components/public-page/bars"
import { PageHeader, Start } from "@/components/public-page/parts"
import shared from "@/components/public-page/public-page.module.css"
import { Visit } from "@/components/public-page/visit"
import { SiteFooter } from "@/components/site-footer/site-footer"
import styles from "./about.module.css"
import { Bath } from "./bath"
import { CANT_DO, COUNT_ON } from "./content"
import { FOOD_PICTURE } from "./food"
import { Mess } from "./mess"

/**
 * The name in large letters. The scenes fill the word marked `data-word` with food; the empty
 * element after it stands on the line the letters stand on, so they know where that is.
 */
function Name({ className }: { className: string }) {
  return (
    <p aria-hidden="true" className={className}>
      <span data-word="">
        Dirty
        <i data-baseline="" />
      </span>
      <span>Duty</span>
    </p>
  )
}

const bubble = (x: number, y: number, r: number) =>
  ({ "--x": `${x.toFixed(1)}%`, "--y": y, "--r": r.toFixed(2) }) as CSSProperties

/** Where each bubble of the foam is and its size. The last one closes a gap at the right edge. */
const FOAM = [
  ...Array.from({ length: 74 }, (_, i) =>
    bubble(((i * 13.7) % 104) - 2, (i * 53) % 40, 3.2 + ((i * 37) % 23) / 3.4),
  ),
  bubble(100, 21, 6),
]

/** The public page about DirtyDuty. Only the two scenes with food need JavaScript. */
export function AboutPage() {
  // Early, but after what the first screen needs to be read.
  preload(FOOD_PICTURE, { as: "image", fetchPriority: "low" })
  const supportEmail = getSupportEmail()
  return (
    <>
      <div className={`${shared.page} ${styles.page}`}>
        <PageHeader />
        <main>
          <section className={styles.first} data-bar="">
            <Mess />
            <i className={styles.sauce} data-bar="" />
            <div className={styles.wrap}>
              <Name className={styles.name} />
              <div className={styles.intro} data-intro="">
                <h1>We took the worst job in the house.</h1>
                <p className={styles.lead}>
                  Not the dishes. The asking. DirtyDuty remembers the chores and whose turn it is,
                  so nobody at home has to.
                </p>
                <Start>Start your home</Start>
              </div>
            </div>
          </section>
          <section className={styles.story} data-bar="">
            <div className={styles.wrap}>
              <p>
                It started in our own home. One or two people did most of the chores. We tried a
                schedule. We tried asking. Then someone said it:
              </p>
              <p className={styles.said}>“I did it last time.”</p>
              <p>
                They hadn’t. So one of us built an app that remembers. Now the chores get done, and
                nobody has to ask.
              </p>
            </div>
          </section>
          <section className={styles.cant} data-bar="">
            <div className={styles.wrap}>
              <h2>What it can’t do.</h2>
              <ul>
                {CANT_DO.map(({ what, why }) => (
                  <li key={what}>
                    <b>{what}</b>
                    <span>{why}</span>
                  </li>
                ))}
              </ul>
            </div>
          </section>
          <div aria-hidden="true" className={styles.foam} data-bar="">
            {FOAM.map((style, index) => (
              <i key={index} style={style} />
            ))}
          </div>
          <section className={styles.count} data-bar="">
            <div className={styles.wrap}>
              <h2>What you can count on.</h2>
              <div className={styles.bubbles}>
                {COUNT_ON.map(({ title, text }) => (
                  <div key={title}>
                    <h3>{title}</h3>
                    <p>{text}</p>
                  </div>
                ))}
              </div>
            </div>
          </section>
          <section className={styles.wash} data-bar="">
            <div className={`${styles.wrap} ${styles.bath}`}>
              <Bath />
              <Name className={styles.name} />
            </div>
            <div className={`${styles.wrap} ${styles.after}`}>
              <h2>It’s dirty. It’s a duty. And then it’s done.</h2>
              <p>That’s the name explained.</p>
            </div>
          </section>
          <section className={styles.end} data-bar="">
            <div className={styles.wrap}>
              <div className={styles.broken}>
                <h2>
                  <span>Something broken?</span> <span>Got an idea?</span>
                </h2>
                <p>A real person reads every message.</p>
                {supportEmail && <a href={`mailto:${supportEmail}`}>{supportEmail}</a>}
              </div>
              <div className={styles.who}>
                <div>
                  <h2>Who’s it for?</h2>
                  <p>Anyone who shares a sink.</p>
                  <p className={styles.homes}>
                    <a href="/roommates">Roommates</a>
                    <a href="/couples">Couples</a>
                    <a href="/families">Families</a>
                  </p>
                </div>
                <Start>Start your home</Start>
              </div>
            </div>
          </section>
        </main>
        <Visit />
      </div>
      <SiteFooter address="/about" column={styles.wrap} />
      <Bars first={{ top: "#fff4d8", bottom: "#d5380f" }} />
    </>
  )
}
