import type { Metadata } from "next"
import { LegalContact, LegalContactBlock } from "@/components/chore-sync/legal-contact"
import { LegalDocumentLink } from "@/components/chore-sync/legal-document-link"
import {
  LegalDocumentContents,
  LegalDocumentLayout,
  LegalSection,
  type LegalDocumentSectionLink,
} from "@/components/chore-sync/legal-document-layout"
import styles from "@/components/chore-sync/legal-document-layout.module.css"

export const metadata: Metadata = {
  title: "Terms of Service",
  description: "Terms of Service for DirtyDuty.",
}

const sections: LegalDocumentSectionLink[] = [
  { id: "terms-short-version", label: "The short version" },
  { id: "terms-1", label: "1. About these terms" },
  { id: "terms-2", label: "2. Who can use DirtyDuty" },
  { id: "terms-3", label: "3. Your account" },
  { id: "terms-4", label: "4. Households" },
  { id: "terms-5", label: "5. Your content" },
  { id: "terms-6", label: "6. Rules for using DirtyDuty" },
  { id: "terms-7", label: "7. Reminders are not guaranteed" },
  { id: "terms-8", label: "8. Other companies’ services" },
  { id: "terms-9", label: "9. Price" },
  { id: "terms-10", label: "10. Changes to the Service" },
  { id: "terms-11", label: "11. Leaving, suspension and closing accounts" },
  { id: "terms-12", label: "12. Our rights in DirtyDuty" },
  { id: "terms-13", label: "13. No promises beyond these terms" },
  { id: "terms-14", label: "14. Limits on our responsibility" },
  { id: "terms-15", label: "15. Solving problems" },
  { id: "terms-16", label: "16. Changes to these terms" },
  { id: "terms-17", label: "17. Other points" },
  { id: "terms-18", label: "18. Contact" },
]

export default function TermsPage() {
  return (
    // The date must match LegalDocumentVersions in the backend (see legal-pages.test.tsx).
    <LegalDocumentLayout
      effectiveDate="December 26, 2026"
      eyebrow="LEGAL DOCUMENTS"
      title="DirtyDuty Terms of Service"
    >
      <main className={styles.main}>
        <article className={styles.article}>
          <LegalDocumentContents sections={sections} />
          <section aria-labelledby="terms-short-version" className={styles.glance}>
            <h2 id="terms-short-version">The short version</h2>
            <div className={styles.glanceBody}>
              <ul>
                <li>
                  You must be 13 or older, and have a parent’s or guardian’s agreement if you are
                  under the age of majority.
                </li>
                <li>Your content stays yours.</li>
                <li>Treat the people in your household with respect.</li>
                <li>
                  DirtyDuty helps you organize chores. Don’t rely on it for anything where a missed
                  reminder could cause harm.
                </li>
                <li>The Service is free today. We will never charge you without your agreement.</li>
              </ul>
              <p>This summary is here to help. The full terms below are what apply.</p>
            </div>
          </section>

          <div className={styles.sections}>
            <LegalSection id="terms-1" title="1. About these terms">
              <p>
                {/* data-nosnippet: search results don't quote the operator's name. */}
                <span data-nosnippet>
                  These terms are an agreement between you and Farhan Habib, who operates DirtyDuty
                  in Nova Scotia, Canada (“DirtyDuty”, “we”, “us”).
                </span>{" "}
                They cover the DirtyDuty website and app (the “Service”).
              </p>
              <p>
                You accept them when you create an account. If you don’t agree, please don’t use the
                Service. Our <LegalDocumentLink path="/privacy">Privacy Policy</LegalDocumentLink>{" "}
                explains how we handle personal information.
              </p>
            </LegalSection>

            <LegalSection id="terms-2" title="2. Who can use DirtyDuty">
              <p>
                You must be at least 13. If you are under the age of majority where you live, a
                parent or guardian must read these terms and agree to them for you.
              </p>
              <p>DirtyDuty is for personal household use.</p>
            </LegalSection>

            <LegalSection id="terms-3" title="3. Your account">
              <ul>
                <li>
                  Give accurate information, and tell us if you lose access to your email address.
                </li>
                <li>Keep your password private, and don’t share your account.</li>
                <li>Tell us quickly if you think someone else has used your account.</li>
              </ul>
              <p>
                You are responsible for what happens through your account, unless it happens because
                of our mistake or without your fault.
              </p>
            </LegalSection>

            <LegalSection id="terms-4" title="4. Households">
              <p>
                <strong>Owners and admins</strong> can invite and remove people, change roles and
                settings, manage chores, set a member as away, see the full activity record and turn
                the Wall of Shame on or off. Only an owner can transfer or delete the household.
                Please use these powers fairly.
              </p>
              <p>
                <strong>Invite links</strong> let people join your household. Any member can share
                the link. Share it only with people the household wants there.
              </p>
              <p>
                <strong>Disagreements</strong> about chores, money or living together are between
                the members. We don’t settle them, and points, streaks and awards are only for fun.
                They have no cash value.
              </p>
            </LegalSection>

            <LegalSection id="terms-5" title="5. Your content">
              <p>
                You keep ownership of what you add to DirtyDuty, such as chores, posts and lists.
                You allow us to store, copy and display it only so we can provide, secure and fix
                the Service. This permission ends when the content is deleted, except for copies in
                backups until they expire and content that stays with a household as our Privacy
                Policy describes.
              </p>
              <p>
                You must have the right to add what you add. Don’t post private information about
                other people without their agreement.
              </p>
              <p>If you send us an idea or feedback, we may use it without paying you.</p>
            </LegalSection>

            <LegalSection id="terms-6" title="6. Rules for using DirtyDuty">
              <p>Don’t:</p>
              <ul>
                <li>break the law</li>
                <li>harass, threaten, bully or impersonate anyone</li>
                <li>
                  add content that is illegal, hateful, sexually explicit or belongs to someone else
                </li>
                <li>try to get into an account or household that isn’t yours</li>
                <li>
                  upload harmful code, overload the Service or collect data from it automatically
                </li>
                <li>get around security or limits</li>
                <li>copy, resell or rent the Service</li>
              </ul>
              <p>
                If you find a security problem, please report it privately to <LegalContact />.
                Don’t access other people’s information or disrupt the Service while looking into
                it.
              </p>
            </LegalSection>

            <LegalSection id="terms-7" title="7. Reminders are not guaranteed">
              <p>
                Reminders can be late or fail to arrive because of your device, browser, settings or
                network, or a fault on our side. Don’t rely on DirtyDuty for medicine, child or
                elder care, fire or gas safety, or anything else where a missed reminder could cause
                harm.
              </p>
            </LegalSection>

            <LegalSection id="terms-8" title="8. Other companies’ services">
              <p>
                Some features depend on other companies, such as Google Sign-In and your browser’s
                push service. Their own terms apply to your use of them, and we don’t control them.
              </p>
            </LegalSection>

            <LegalSection id="terms-9" title="9. Price">
              <p>
                DirtyDuty is free. If we add paid features, we will show you the price, any taxes,
                and how renewal and cancellation work before you agree. We won’t turn a free account
                into a paid one without your consent.
              </p>
            </LegalSection>

            <LegalSection id="terms-10" title="10. Changes to the Service">
              <p>
                We may add, change or remove features. If we plan to close DirtyDuty, we will try to
                give you at least 30 days’ notice in the app or by email.
              </p>
            </LegalSection>

            <LegalSection id="terms-11" title="11. Leaving, suspension and closing accounts">
              <p>
                You can stop using DirtyDuty at any time, and you can delete your account in the
                app. Our Privacy Policy explains what is removed.
              </p>
              <p>
                We may limit, suspend or close an account that seriously or repeatedly breaks these
                terms, puts others or the Service at risk, or must be closed by law. When it’s
                reasonable and safe, we will tell you why and give you a chance to fix the problem
                first. If you think we got it wrong, write to <LegalContact /> and we will review
                it.
              </p>
            </LegalSection>

            <LegalSection id="terms-12" title="12. Our rights in DirtyDuty">
              <p>
                The DirtyDuty name, logo, design and software belong to us or to those who license
                them to us. We give you a personal, limited right to use the Service under these
                terms. Open-source parts are covered by their own licences.
              </p>
              <p>
                If you believe something on DirtyDuty infringes your copyright, write to{" "}
                <LegalContact />. Tell us what it is, where it appears and how to reach you.
              </p>
            </LegalSection>

            <LegalSection id="terms-13" title="13. No promises beyond these terms">
              <p>
                We work to keep DirtyDuty useful and reliable, but we provide it “as is” and “as
                available”. As far as the law allows, we make no other warranties or conditions,
                whether express or implied, including that the Service will be uninterrupted,
                error-free or suitable for a particular purpose.
              </p>
              <p>
                <strong>
                  Some places don’t allow these limits. Nothing in these terms takes away consumer
                  rights that the law says cannot be waived.
                </strong>
              </p>
            </LegalSection>

            <LegalSection id="terms-14" title="14. Limits on our responsibility">
              <p>As far as the law allows:</p>
              <ul>
                <li>
                  we are not responsible for indirect or consequential losses, or for lost profits
                  or data, that result from using the Service or being unable to use it
                </li>
                <li>
                  our total responsibility for all claims about the Service is limited to the
                  greater of CAD $100 and what you paid us in the 12 months before the claim
                </li>
              </ul>
              <p>
                These limits don’t apply to fraud, intentional harm, gross negligence, or anything
                else the law doesn’t let us limit.
              </p>
            </LegalSection>

            <LegalSection id="terms-15" title="15. Solving problems">
              <p>
                If something goes wrong, please write to <LegalContact /> first. We will try to
                settle it with you within 30 days.
              </p>
              <p>
                The laws of Nova Scotia and the federal laws of Canada apply to these terms, and the
                courts of Nova Scotia can hear disputes about them. If you are a consumer, you keep
                the protection of the mandatory laws where you live, and any right to bring a claim
                in your local courts.
              </p>
            </LegalSection>

            <LegalSection id="terms-16" title="16. Changes to these terms">
              <p>
                We may update these terms. If a change matters to your rights, we will tell you in
                the app or by email at least 30 days before it applies and ask you to accept it.
                Changes needed for legal or security reasons may apply sooner. If you don’t agree,
                you can delete your account before the change applies.
              </p>
            </LegalSection>

            <LegalSection id="terms-17" title="17. Other points">
              <ul>
                <li>If part of these terms can’t be enforced, the rest still applies.</li>
                <li>If we don’t enforce a term right away, we can still do so later.</li>
                <li>
                  You can’t transfer your account to someone else. We may transfer these terms to
                  someone who takes over DirtyDuty, and we will tell you if that happens.
                </li>
                <li>
                  These terms and the Privacy Policy describe our whole agreement about the Service.
                </li>
              </ul>
            </LegalSection>

            <LegalSection id="terms-18" title="18. Contact">
              <LegalContactBlock name="Farhan Habib, DirtyDuty" />
            </LegalSection>
          </div>
        </article>
      </main>
    </LegalDocumentLayout>
  )
}
