/* eslint-disable @next/next/no-html-link-for-pages -- normal page loads on purpose: see HelpPage */
import type { ReactNode } from "react"
import { getSupportEmail } from "@/components/chore-sync/support-message"
import { LogoMark } from "@/components/landing/v8/logo"
import { helpText } from "@/lib/help/answers"
import styles from "./help.module.css"
import { HelpSearch } from "./help-search"

/**
 * The frame of every help page. Links between pages are plain: each page is complete by itself, and
 * the landing page and the app have root layouts of their own.
 */
export function HelpPage({ children }: { children: ReactNode }) {
  const email = getSupportEmail()
  return (
    <div className={styles.help}>
      {children}
      <footer className={styles.footer}>
        <div className={`${styles.wrap} ${styles.footerRow}`}>
          <div>
            <h2>Still stuck?</h2>
            {email && (
              <>
                <p>Write to us and a person will read it.</p>
                <a className={styles.mail} href={`mailto:${email}`}>
                  {email}
                </a>
              </>
            )}
          </div>
          <nav aria-label="DirtyDuty" className={styles.footerLinks}>
            <a href="/">DirtyDuty</a>
            <a href="/privacy">Privacy Policy</a>
            <a href="/terms">Terms of Service</a>
          </nav>
        </div>
      </footer>
    </div>
  )
}

/**
 * `search`: with the search box, on answers. Opened from the home screen there is no browser and so
 * no Back button: help.module.css then shows the way back to the app instead of "Get started free".
 */
export function HelpHeader({ search = false }: { search?: boolean }) {
  return (
    <header className={`${styles.top} ${search ? styles.withSearch : ""}`}>
      <a className={styles.logo} href="/help">
        <LogoMark className={styles.mark} id="help-mark" />
        <b>Help</b>
      </a>
      {search && <HelpSearch email={getSupportEmail()} hint="Search help" />}
      <a className={`${styles.pill} ${styles.start}`} href="/join">
        Get started free
      </a>
      <a className={`${styles.pill} ${styles.back}`} href="/?screen=help-support">
        Back to DirtyDuty
      </a>
    </header>
  )
}

/** An answer's text, with the support address as a link. */
export function HelpText({ text }: { text: string }) {
  const email = getSupportEmail()
  const [before, after] = text.split("{email}")
  if (after === undefined || !email) return helpText(text, email)
  return (
    <>
      {before}
      <a href={`mailto:${email}`}>{email}</a>
      {after}
    </>
  )
}
