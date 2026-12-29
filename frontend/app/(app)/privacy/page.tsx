import type { Metadata } from "next"
import { LegalContact, LegalContactBlock } from "@/components/chore-sync/legal-contact"
import {
  LegalDocumentContents,
  LegalDocumentLayout,
  LegalSection,
  LegalTable,
  type LegalDocumentSectionLink,
} from "@/components/chore-sync/legal-document-layout"
import styles from "@/components/chore-sync/legal-document-layout.module.css"

export const metadata: Metadata = {
  title: "Privacy Policy",
  description: "Privacy Policy for DirtyDuty.",
}

const sections: LegalDocumentSectionLink[] = [
  { id: "privacy-short-version", label: "The short version" },
  { id: "privacy-1", label: "1. Who we are" },
  { id: "privacy-2", label: "2. What we collect and why" },
  { id: "privacy-3", label: "3. Who can see it in your household" },
  { id: "privacy-4", label: "4. Who else receives it" },
  { id: "privacy-5", label: "5. Where it is stored" },
  { id: "privacy-6", label: "6. Cookies and storage on your device" },
  { id: "privacy-7", label: "7. Emails and notifications" },
  { id: "privacy-8", label: "8. How long we keep it" },
  { id: "privacy-9", label: "9. Deleting your account or household" },
  { id: "privacy-10", label: "10. How we protect it" },
  { id: "privacy-11", label: "11. Your choices and rights" },
  { id: "privacy-12", label: "12. Children and teens" },
  { id: "privacy-13", label: "13. Changes to this policy" },
  { id: "privacy-14", label: "14. Contact" },
]

export default function PrivacyPage() {
  return (
    // The date must match LegalDocumentVersions in the backend (see legal-pages.test.tsx).
    <LegalDocumentLayout
      effectiveDate="December 27, 2026"
      eyebrow="PRIVACY"
      title="DirtyDuty Privacy Policy"
    >
      <main className={styles.main}>
        <article className={styles.article}>
          <LegalDocumentContents sections={sections} />
          <section aria-labelledby="privacy-short-version" className={styles.glance}>
            <h2 id="privacy-short-version">The short version</h2>
            <div className={styles.glanceBody}>
              <ul>
                <li>
                  We collect what we need to run a shared chore app: your name, your email and what
                  your household adds.
                </li>
                <li>
                  People in your household can see most of what you do in it. That is the point of
                  the app.
                </li>
                <li>We don’t sell your information, show ads or use outside tracking tools.</li>
                <li>You can delete your account in the app.</li>
                <li>DirtyDuty is for people aged 13 and over.</li>
              </ul>
            </div>
          </section>

          <div className={styles.sections}>
            <LegalSection id="privacy-1" title="1. Who we are">
              <p>
                {/* data-nosnippet: search results don't quote the operator's name. */}
                <span data-nosnippet>
                  DirtyDuty is operated by Farhan Habib in Nova Scotia, Canada (“DirtyDuty”, “we”,
                  “us”). Farhan Habib is also the person responsible for privacy.
                </span>
              </p>
              <p>
                Privacy contact: <LegalContact />
              </p>
              <p>This policy covers the DirtyDuty website and app (the “Service”).</p>
            </LegalSection>

            <LegalSection id="privacy-2" title="2. What we collect and why">
              <LegalTable
                columns={["Information", "What it includes", "Why we use it"]}
                rows={[
                  [
                    "Account",
                    "Display name, email address, time zone, whether your email is verified, that you confirmed you are 13 or over, and which versions of our terms and policy you accepted and when",
                    "To create and secure your account and to show who is who in a household",
                  ],
                  [
                    "Sign-in",
                    "A protected (hashed) form of your password, never the password itself. With Google Sign-In: your name, email address and a Google account identifier",
                    "To sign you in",
                  ],
                  [
                    "Household",
                    "Household name, description and time zone, members, roles, and joining or leaving dates",
                    "To run shared households",
                  ],
                  [
                    "Chores",
                    "Chores, checklists, categories, schedules, who is assigned, requests to swap or hand over a chore, answers to them, and who completed what and when",
                    "To plan chores and share them out",
                  ],
                  [
                    "Board",
                    "Posts, events, shared lists and items, who has seen a post, and who added, claimed or bought an item",
                    "To share news and lists",
                  ],
                  [
                    "Away dates",
                    "The days you are away, or that you are away until you return. An owner or admin can also set these for you",
                    "To pause chores or pass them to others",
                  ],
                  [
                    "Progress",
                    "Points, streaks, quests, medals, titles, monthly awards and thanks",
                    "To show progress and recognise people",
                  ],
                  [
                    "Activity",
                    "A record of changes in the household, such as a chore being created, completed or reassigned",
                    "So members can see what happened and settle mix-ups",
                  ],
                  [
                    "Notifications",
                    "Your notification settings, the notifications sent to you and, if you turn on push, the address your browser gives us to reach your device",
                    "To remind you and tell you about changes",
                  ],
                  [
                    "Usage",
                    "A few steps, such as opening the app, signing up, joining a household or finishing a first chore, plus whether you used a phone or computer and whether the app is installed",
                    "To see where people get stuck and improve the Service",
                  ],
                  [
                    "Technical and security",
                    "IP address, browser details, request times, session identifiers and records of failed sign-ins",
                    "To keep the Service working and stop abuse",
                  ],
                  ["Support", "Your email address and what you write to us", "To answer you"],
                ]}
              />
              <p>
                We don’t ask for payment details, precise location, contacts, health information or
                government ID. Please don’t put sensitive information in chores, posts or lists.
              </p>
              <p>
                Most of this comes from you. Some comes from other members, for example when someone
                assigns you a chore, and some comes from Google if you sign in with it.
              </p>
            </LegalSection>

            <LegalSection id="privacy-3" title="3. Who can see it in your household">
              <p>
                Members of your household can see your display name, role, chores, completed chores,
                posts, list activity, requests and answers, away dates, streaks, medals, awards and
                thanks.
              </p>
              <ul>
                <li>
                  <strong>Activity:</strong> owners and admins can see the household’s full activity
                  record. Every member can see the history of an individual chore.
                </li>
                <li>
                  <strong>Wall of Shame:</strong> this is an optional monthly joke award that names
                  the member who left the most chores unfinished. Owners and admins can turn it on
                  or off for the household.
                </li>
                <li>
                  <strong>After you leave:</strong> past chores and activity stay with the household
                  and can still show your name until you delete your account.
                </li>
              </ul>
              <p>Join only households with people you are happy to share this with.</p>
            </LegalSection>

            <LegalSection id="privacy-4" title="4. Who else receives it">
              <p>We don’t sell your information, and we don’t share it for advertising.</p>
              <p>We use these companies to run the Service:</p>
              <LegalTable
                columns={["Provider", "What it does"]}
                rows={[
                  ["Oracle Cloud", "Hosts the app and database in Montreal, Canada"],
                  [
                    "Cloudflare",
                    "Carries traffic between you and our servers and blocks attacks, so it handles your IP address and what the app sends and receives. It also forwards email sent to our support address",
                  ],
                  [
                    "Resend",
                    "Delivers account emails, such as verification, password-reset and security messages",
                  ],
                  ["Google", "Provides Google Sign-In, if you choose it"],
                  [
                    "Apple, Google, Microsoft or Mozilla",
                    "Delivers push notifications to your device, depending on your browser, if you turn them on",
                  ],
                  [
                    "Our email provider",
                    "Receives and stores messages you send to our support address",
                  ],
                ]}
              />
              <p>
                We may also share information when the law requires it, to investigate abuse or a
                security problem, or to protect someone’s safety. If DirtyDuty is ever transferred
                to a new owner or company, your information may move with it. This policy will
                continue to apply, and we will tell you before anything changes.
              </p>
            </LegalSection>

            <LegalSection id="privacy-5" title="5. Where it is stored">
              <p>
                Our servers are in Montreal, Canada. Cloudflare passes traffic through its own data
                centers, which may be in other countries. Our providers may handle information in
                other countries, including the United States. Courts and authorities in those
                countries may be able to access it under their laws. We remain responsible for
                information our providers handle for us.
              </p>
            </LegalSection>

            <LegalSection id="privacy-6" title="6. Cookies and storage on your device">
              <ul>
                <li>
                  <strong>Cookies:</strong> we use only the cookies needed to keep you signed in and
                  protect your session. Cloudflare may also set a security cookie if it needs to
                  check that a visitor isn’t a bot.
                </li>
                <li>
                  <strong>Browser storage:</strong> we store preferences such as your theme, how you
                  last signed in on this device, small reminders of what you have already seen, an
                  invite link you opened but haven’t used yet and, briefly, a password-reset code
                  while you use it. If a sign-up is refused because of age, your browser remembers
                  that until you close the tab.
                </li>
                <li>
                  <strong>Usage identifier:</strong> before you sign in, a random identifier in your
                  browser counts visits and sign-up steps. When you sign up or sign in, it is linked
                  to your account so we can measure those steps.
                </li>
                <li>
                  <strong>Do Not Track and Global Privacy Control:</strong> if your browser sends
                  either signal, we don’t create or send that identifier. Steps you take once signed
                  in are still counted.
                </li>
              </ul>
              <p>We don’t let other companies track you across websites through DirtyDuty.</p>
            </LegalSection>

            <LegalSection id="privacy-7" title="7. Emails and notifications">
              <p>
                We email you to verify your address, reset your password and tell you important
                things about your account or the Service. We don’t send marketing emails. If that
                changes, we will ask first, and every message will have an unsubscribe link.
              </p>
              <p>
                Push notifications are optional. You can turn them off in the app or in your device
                settings.
              </p>
            </LegalSection>

            <LegalSection id="privacy-8" title="8. How long we keep it">
              <LegalTable
                columns={["Information", "Kept for"]}
                rows={[
                  ["Account details", "Until you delete your account"],
                  ["Chores, completed chores and progress", "As long as the household exists"],
                  ["Activity record", "12 months"],
                  ["Notifications", "30 days, or until an open request in one is settled"],
                  ["Board posts", "30 days after they move to past posts"],
                  [
                    "Bought list items",
                    "Up to 2 days after they are bought. Up to 200 recent item names stay as suggestions for the household",
                  ],
                  [
                    "Individual usage events",
                    "180 days. Daily totals that don’t identify anyone are kept",
                  ],
                  ["Unfinished sign-ups", "Normally 30 days"],
                  ["Sign-in sessions", "30 days after you last used the app"],
                  ["Server logs", "A limited time, until they are overwritten"],
                  ["Backups", "About 30 days"],
                ]}
              />
              <p>
                We may keep something longer if the law requires it or if we need it to resolve a
                dispute or security problem.
              </p>
            </LegalSection>

            <LegalSection id="privacy-9" title="9. Deleting your account or household">
              <p>
                You can delete your account in the app under Privacy & Security. If you own a
                household, first transfer it or delete it. If you haven’t finished signing up, your
                account is normally deleted after 30 days, or sooner if you write to us.
              </p>
              <p>
                <strong>When you delete your account:</strong>
              </p>
              <ul>
                <li>
                  We remove your name, email address, sign-in details, Google link, notifications,
                  notification settings, push details and away dates.
                </li>
                <li>Your usage events are disconnected from you.</li>
                <li>Board posts and list items stay for the household without your name.</li>
                <li>
                  Records of chores, activity and progress stay so the household’s history still
                  adds up. They no longer show your name.
                </li>
                <li>
                  Words you or others typed, such as a name in a chore title or post, stay until
                  someone in the household removes them.
                </li>
              </ul>
              <p>
                <strong>When an owner deletes a household,</strong> its chores, history, activity,
                Board, lists and progress are permanently deleted for everyone. Members keep the
                medals they earned there, but lose the points, which can lower their level.
              </p>
              <p>
                Deleted information can remain in backups until those backups expire. Neither kind
                of deletion can be undone.
              </p>
            </LegalSection>

            <LegalSection id="privacy-10" title="10. How we protect it">
              <p>
                We use encrypted connections, hashed passwords, limits on repeated sign-in attempts
                and checks on who can see each household. Only the operator can access the live
                systems, and only to run, fix or secure the Service or to help you.
              </p>
              <p>
                No system is perfectly secure. If a breach creates a real risk of significant harm
                to you, we will tell you and report it to the authorities as the law requires.
              </p>
            </LegalSection>

            <LegalSection id="privacy-11" title="11. Your choices and rights">
              <p>Wherever you live, you can:</p>
              <ul>
                <li>ask what information we hold about you and get a copy</li>
                <li>correct your name in the app, or ask us to correct something else</li>
                <li>delete your account</li>
                <li>
                  withdraw your consent, although we may then be unable to provide the Service
                </li>
                <li>ask a question or make a complaint</li>
              </ul>
              <p>
                Write to <LegalContact />. We will reply within 30 days and may need to confirm it’s
                you first. We won’t treat you differently for using these rights.
              </p>
              <p>
                If you aren’t satisfied, people in Canada can contact the{" "}
                <a href="https://www.priv.gc.ca/">Office of the Privacy Commissioner of Canada</a>.
                You can also contact the privacy regulator or attorney general where you live.
              </p>
            </LegalSection>

            <LegalSection id="privacy-12" title="12. Children and teens">
              <p>
                DirtyDuty is for people aged 13 and over, and we don’t knowingly collect information
                from anyone younger. We ask for your birth month and year to check this. We don’t
                keep them, only the date the check was passed or refused. If you are under the age
                of majority where you live, a parent or guardian must agree to you using it.
              </p>
              <p>
                If you think a child under 13 has an account, write to <LegalContact />. We will
                look into it and delete the account and its information. If someone who already has
                an account tells us they are under 13, we lock the account straight away and
                normally delete it about 30 days later. This gives a parent or guardian time to
                write to us if it was a mistake.
              </p>
              <p>
                Please don’t add details about younger children to chores or posts beyond what your
                household needs.
              </p>
            </LegalSection>

            <LegalSection id="privacy-13" title="13. Changes to this policy">
              <p>
                We will change the effective date whenever we update this policy. If a change
                matters to how we use your information, we will tell you in the app or by email
                before it applies and ask you to review it. You can ask us for earlier versions.
              </p>
            </LegalSection>

            <LegalSection id="privacy-14" title="14. Contact">
              <LegalContactBlock name="Farhan Habib, DirtyDuty" />
            </LegalSection>
          </div>
        </article>
      </main>
    </LegalDocumentLayout>
  )
}
