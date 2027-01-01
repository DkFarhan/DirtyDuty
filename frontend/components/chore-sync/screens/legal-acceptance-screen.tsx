"use client"

import { useCallback, useState } from "react"
import {
  AGE_REFUSAL_MESSAGE,
  MINIMUM_AGE_MESSAGE,
  ApiError,
  ageRefusal,
  api,
  isBirthMonthError,
} from "@/lib/auth/api"
import { wasAgeRefused } from "@/lib/auth/age-refusal"
import { type AuthUser, useAuth } from "@/lib/auth/auth-context"
import { useChoreSync } from "@/lib/chore-sync/store"
import { BrandHeader } from "@/components/brand/brand-header"
import type { Theme } from "@/components/theme/theme-provider"
import { getLegalDocumentUrl } from "@/lib/chore-sync/legal-navigation"
import { useFocusOnError } from "@/lib/forms/use-focus-on-error"
import { useClearOnReconnect } from "@/lib/connection"
import { ArrowRight } from "lucide-react"
import { AccountDeletion, useGoogleReauthMessage } from "../account-deletion"
import {
  BIRTH_MONTH_MESSAGE,
  BirthMonthFields,
  NO_BIRTH_MONTH,
  toBirthMonth,
} from "../birth-month-fields"
import { getSupportEmail } from "../support-message"
import profileStyles from "./profile-screen-view.module.css"
import styles from "./setup-screens.module.css"

const TERMS_MESSAGE = "Please accept the Terms of Service and acknowledge the Privacy Policy."

/**
 * Shown over every screen until someone has accepted the current terms and answered when they were
 * born. Under 13, an existing account stays here, locked. Both can delete the account or sign out.
 */
export function LegalAcceptanceScreen({ theme = "light" }: { theme?: Exclude<Theme, "system"> }) {
  const { user, logout } = useAuth()
  const { redirect, resetUserData } = useChoreSync()
  const reauthMessage = useGoogleReauthMessage()
  const [deleting, setDeleting] = useState(false)
  const [signingOut, setSigningOut] = useState(false)
  const [error, setError] = useState("")
  useClearOnReconnect(error, () => setError(""))
  const ownedHouseholds = user?.ownedHouseholds ?? []
  // Asked again each time: support may have transferred or deleted one meanwhile.
  const checkOwnership = useCallback(
    async () => (await api.get<AuthUser>("/api/auth/me")).ownedHouseholds ?? [],
    [],
  )

  const signOut = async () => {
    if (signingOut) return
    setSigningOut(true)
    setError("")
    try {
      await logout()
      resetUserData()
      redirect("login")
    } catch (cause) {
      setError(cause instanceof ApiError ? cause.message : "Unable to sign out. Please try again.")
    } finally {
      setSigningOut(false)
    }
  }

  // A new account on a browser where sign-up was just refused doesn't get to answer again.
  const refusedHere = !user?.ageRefused && user?.signUpUnfinished === true && wasAgeRefused()
  const heading = user?.ageRefused
    ? { eyebrow: "Account locked", title: "Your account is locked", text: MINIMUM_AGE_MESSAGE }
    : refusedHere
      ? {
          eyebrow: "Create account",
          title: "Sign-up isn’t available",
          text: AGE_REFUSAL_MESSAGE,
        }
      : {
          eyebrow: "Legal updates",
          title: "Review our policies",
          text: user?.ageConfirmationRequired
            ? "DirtyDuty's Terms of Service and Privacy Policy have been updated or need your acknowledgement. Please review both to continue using your account."
            : "We’ve updated our Privacy Policy. DirtyDuty now uses Cloudflare to protect the app, so your traffic will pass through it. Please review it to continue.",
        }

  return (
    <main className={styles.page}>
      <div className={styles.shell}>
        <BrandHeader />
        <section className={styles.formContent}>
          <div className={styles.formHeading}>
            <p className={styles.eyebrow}>{heading.eyebrow}</p>
            <h1 className={styles.title}>{heading.title}</h1>
            <p className={styles.description}>{heading.text}</p>
          </div>
          <div className={styles.formCard}>
            {reauthMessage && (
              <p className={`${styles.description} mb-4`} role="status">
                {reauthMessage}
              </p>
            )}
            {user?.ageRefused && <LockedAccountHelp ownsHousehold={ownedHouseholds.length > 0} />}
            {!user?.ageRefused && !refusedHere && !deleting && (
              <ReviewForm busy={signingOut} key={user?.userId} />
            )}

            {deleting && (
              <div
                className={`${profileStyles.uiTheme} ${theme === "light" ? profileStyles.uiLight : ""} mt-4`}
              >
                <h2 className="sr-only" id="personal-data-heading">
                  Delete my account
                </h2>
                <AccountDeletion
                  checkOwnership={checkOwnership}
                  knownHouseholds={ownedHouseholds}
                  onClose={() => setDeleting(false)}
                  reauthReturnTo="legal-acceptance"
                  resume
                  theme={theme}
                />
              </div>
            )}

            {error && (
              <p className={styles.error} role="alert">
                {error}
              </p>
            )}
            <div className={styles.personalizationActions}>
              {!deleting && (
                <button
                  className={styles.quietButton}
                  disabled={signingOut}
                  onClick={() => setDeleting(true)}
                  type="button"
                >
                  Delete my account
                </button>
              )}
              <button
                className={styles.quietButton}
                disabled={signingOut}
                onClick={() => void signOut()}
                type="button"
              >
                Sign out
              </button>
            </div>
          </div>
        </section>
      </div>
    </main>
  )
}

function ReviewForm({ busy: leaving }: { busy: boolean }) {
  const { user, completeLegalAcceptance } = useAuth()
  const { redirect, resetUserData } = useChoreSync()
  const asksAge = user?.ageConfirmationRequired === true
  const [accepted, setAccepted] = useState(false)
  // Only ever in this form's memory: not in storage, a URL or analytics.
  const [born, setBorn] = useState(NO_BIRTH_MONTH)
  const [bornError, setBornError] = useState<string | null>(null)
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState("")
  useClearOnReconnect(error, () => setError(""))
  const { containerRef, focusError } = useFocusOnError()
  const busy = leaving || saving

  const submit = async (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    if (busy) return
    const bornIn = asksAge ? toBirthMonth(born) : null
    const bornMissing = asksAge && !bornIn
    setBornError(bornMissing ? BIRTH_MONTH_MESSAGE : null)
    setError(accepted ? "" : TERMS_MESSAGE)
    if (bornMissing || !accepted) {
      focusError()
      return
    }

    setSaving(true)
    try {
      // The app then goes on to the screen or invite link this one was covering.
      await completeLegalAcceptance(bornIn ?? undefined)
    } catch (cause) {
      const refusal = ageRefusal(cause)
      if (refusal === "not-allowed") {
        // The new account is gone. The sign-up screen says so, for the rest of this session.
        resetUserData()
        redirect("register")
        return
      }
      if (refusal === "locked") return
      if (isBirthMonthError(cause)) setBornError(BIRTH_MONTH_MESSAGE)
      else {
        setError(
          cause instanceof ApiError
            ? cause.message
            : "Unable to save your acknowledgement. Please try again.",
        )
      }
      focusError()
    } finally {
      setSaving(false)
    }
  }

  return (
    <form noValidate onSubmit={(event) => void submit(event)} ref={containerRef}>
      <div className={styles.policyList}>
        <a className={styles.policyLink} href={getLegalDocumentUrl("/terms", "legal-acceptance")}>
          Terms of Service <span aria-hidden="true">↗</span>
        </a>
        <a className={styles.policyLink} href={getLegalDocumentUrl("/privacy", "legal-acceptance")}>
          Privacy Policy <span aria-hidden="true">↗</span>
        </a>
      </div>

      {asksAge && (
        <div className="mt-[21px]">
          <BirthMonthFields
            classNames={{
              group: styles.field,
              legend: "",
              select: styles.input,
              error: styles.fieldError,
            }}
            error={bornError}
            onChange={(value) => {
              setBorn(value)
              setBornError(null)
            }}
            value={born}
          />
        </div>
      )}

      <label className={styles.consent}>
        <input
          aria-describedby={error ? "legal-acceptance-error" : undefined}
          checked={accepted}
          onChange={(event) => {
            setAccepted(event.target.checked)
            if (event.target.checked) setError("")
          }}
          type="checkbox"
        />
        <span>I agree to the Terms of Service and acknowledge the Privacy Policy.</span>
      </label>

      {error && (
        <p className={styles.error} id="legal-acceptance-error" role="alert" tabIndex={-1}>
          {error}
        </p>
      )}

      <div className={styles.personalizationActions}>
        <button className={styles.primaryButton} disabled={busy} type="submit">
          {saving ? "Saving…" : "Continue"}
          <ArrowRight aria-hidden="true" size={17} />
        </button>
      </div>
    </form>
  )
}

/** What happens to a locked account, and whom to write to. */
function LockedAccountHelp({ ownsHousehold }: { ownsHousehold: boolean }) {
  const supportEmail = getSupportEmail()
  const contact = supportEmail ? (
    <>
      write to{" "}
      <a className="font-bold underline underline-offset-2" href={`mailto:${supportEmail}`}>
        {supportEmail}
      </a>
    </>
  ) : (
    "contact support"
  )
  return (
    <div className="grid gap-3 text-[15px] leading-[1.7] text-[var(--page-muted)]">
      {ownsHousehold ? (
        <p>
          Your account will be deleted after 30 days, once your household is transferred or deleted.
          You own a household, so please {contact} to arrange that.
        </p>
      ) : (
        <p>Your account will be deleted after 30 days.</p>
      )}
      <p>If this was a mistake, {contact}.</p>
    </div>
  )
}
