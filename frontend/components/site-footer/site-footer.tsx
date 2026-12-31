/* eslint-disable @next/next/no-html-link-for-pages -- normal page loads on purpose: the server decides what "/" shows */
import { getSupportEmail } from "@/components/chore-sync/support-message"
import { LogoMark, LogoWord } from "@/components/landing/v8/logo"
import { FooterLogoMotion } from "./footer-logo-motion"
import { KeepPlace } from "./keep-place"

/**
 * Links into the landing page's scenes say how far into the scene (data-q, a share of its scroll);
 * the landing page's engine goes there, also when it is opened at such an address.
 */
const SCENES = [
  { id: "vid", at: 0, name: "Watch the film" },
  { id: "take", name: "Fair turns" },
  { id: "board", name: "Board" },
  { id: "remind", at: 0.1, name: "Reminders" },
  { id: "wash", at: 0.96, name: "Medals" },
  { id: "orbs", at: 0.3, name: "Streaks" },
  { id: "rank", at: 0.4, name: "Weekly ranking" },
  { id: "come", at: 0.2, name: "Activity" },
]

/** The pages for one kind of home. A new page only needs a line here. */
const MADE_FOR = [
  { href: "/roommates", name: "Roommates" },
  { href: "/couples", name: "Couples" },
  { href: "/families", name: "Families" },
]

/**
 * The footer of every public page. Its styles are the landing page's (app/(landing)/landing.css),
 * and so is its place in the page: over the end of the section before it, with round corners.
 *
 * `data-web` marks what makes no sense in the app opened from the home screen, where the layout
 * sends every public page but Help to sign-in: it is hidden there.
 */
export function SiteFooter({
  address,
  column = "wrap",
}: {
  /** The page it is on. On the landing page ("/") the engine moves the logo and the scenes. */
  address: string
  /** The class that puts it on the page's own column. */
  column?: string
}) {
  const landing = address === "/"
  // From elsewhere, "see" also shows it to people who are signed in (lib/home-page.ts).
  const landingPage = landing ? "" : "/?see"
  const supportEmail = getSupportEmail()
  const current = (href: string) => (href === address ? "page" : undefined)
  return (
    <footer>
      <div className={column}>
        <div className="ft">
          <nav aria-label="See it" data-web="">
            <h3>See it</h3>
            {SCENES.map(({ id, at, name }) => (
              <a data-q={landing ? at : undefined} href={`${landingPage}#${id}`} key={id}>
                {name}
              </a>
            ))}
          </nav>
          <nav aria-label="Try it" data-web="">
            <h3>Try it</h3>
            <a href="/join">Create an account</a>
            <a href="/login">Sign in</a>
            <a href="/join">Join a household</a>
            {landing ? (
              <a data-open="1" href="#qs">
                Add to your phone
              </a>
            ) : (
              <a aria-current={current("/help/on-my-phone")} href="/help/on-my-phone">
                Add to your phone
              </a>
            )}
          </nav>
          <nav aria-label="Help">
            <h3>Help</h3>
            <a aria-current={current("/help")} href="/help">
              Help
            </a>
            <a data-open={landing ? "0" : undefined} data-web="" href={`${landingPage}#qs`}>
              Questions
            </a>
            {supportEmail && <a href={`mailto:${supportEmail}`}>Contact support</a>}
          </nav>
          <div>
            <nav aria-label="Made for" data-web="">
              <h3>Made for</h3>
              {MADE_FOR.map(({ href, name }) => (
                <a aria-current={current(href)} href={href} key={href}>
                  {name}
                </a>
              ))}
            </nav>
            <nav aria-label="DirtyDuty">
              <h3>DirtyDuty</h3>
              <a aria-current={current("/about")} data-web="" href="/about">
                About
              </a>
              <a href="/privacy">Privacy Policy</a>
              <a href="/terms">Terms of Service</a>
            </nav>
          </div>
          <div className="mk" data-web="">
            <LogoMark id="lg" partIds={["mD", "mA"]} svgId="mark" />
            <LogoWord />
          </div>
        </div>
        <p className="c">© 2026 DirtyDuty. All rights reserved.</p>
      </div>
      {!landing && (
        <>
          <FooterLogoMotion />
          <KeepPlace />
        </>
      )}
    </footer>
  )
}
