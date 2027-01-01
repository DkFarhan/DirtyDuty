"use client"

import { useEffect, useState } from "react"
import { trackAuthStart } from "@/lib/analytics"
import {
  AGE_REFUSAL_MESSAGE,
  ApiError,
  ageRefusal,
  isBirthMonthError,
  registerFieldErrors,
  type RegisterField,
} from "@/lib/auth/api"
import { wasAgeRefused } from "@/lib/auth/age-refusal"
import { useAuth } from "@/lib/auth/auth-context"
import { clearAuthDraft, handOffEmail, readAuthDraft, saveAuthDraft } from "@/lib/auth/auth-draft"
import { useChoreSync } from "@/lib/chore-sync/store"
import { getLegalDocumentUrl } from "@/lib/chore-sync/legal-navigation"
import { useFocusOnError } from "@/lib/forms/use-focus-on-error"
import { useOptionalJoinLink } from "@/lib/household/join-link-context"
import { PasswordInput } from "@/components/ui/password-input"
import { useClearOnReconnect } from "@/lib/connection"
import {
  BIRTH_MONTH_MESSAGE,
  BirthMonthFields,
  NO_BIRTH_MONTH,
  toBirthMonth,
} from "../birth-month-fields"
import { GoogleSignInButton } from "../google-sign-in-button"
import { AuthScreenLayout } from "./auth-screen-layout"
import styles from "./auth-screens.module.css"

type FieldKey = RegisterField | "confirm"

const fields: readonly {
  key: FieldKey
  label: string
  placeholder: string
  type: "text" | "email" | "password"
  autoComplete: string
  hint?: string
}[] = [
  {
    key: "name",
    label: "What should housemates call you?",
    placeholder: "Your name",
    type: "text",
    autoComplete: "name",
    hint: "You can change it later in Profile.",
  },
  {
    key: "email",
    label: "Email",
    placeholder: "you@example.com",
    type: "email",
    autoComplete: "email",
  },
  {
    key: "password",
    label: "Password",
    placeholder: "Create a password",
    type: "password",
    autoComplete: "new-password",
    hint: "At least 12 characters",
  },
  {
    key: "confirm",
    label: "Confirm password",
    placeholder: "Enter your password again",
    type: "password",
    autoComplete: "new-password",
  },
]

const TERMS_MESSAGE =
  "Please agree to the Terms of Service and acknowledge the Privacy Policy to create an account."

/**
 * Only the shape every address has (something@something): the server's @Email is the judge, and
 * it accepts forms a stricter pattern would refuse, like a quoted local part.
 */
function looksLikeEmail(email: string) {
  const at = email.lastIndexOf("@")
  return at > 0 && at < email.length - 1
}

type Form = Record<FieldKey, string>

function validate(form: Form): Partial<Record<FieldKey, string>> {
  const errors: Partial<Record<FieldKey, string>> = {}
  const name = form.name.trim()
  const email = form.email.trim()
  if (name.length < 2 || name.length > 100) {
    errors.name = "Enter a name between 2 and 100 characters."
  }
  if (!email) errors.email = "Enter your email address."
  else if (email.length > 320 || !looksLikeEmail(email)) {
    errors.email = "Enter a valid email address."
  }
  if (form.password.length < 12 || form.password.length > 128) {
    errors.password = "Use between 12 and 128 characters."
  }
  if (!errors.password && form.password !== form.confirm) {
    errors.confirm = "Passwords do not match."
  }
  return errors
}

/** After an answer under 13, for the rest of this browser session: no form to try again with. */
function SignUpRefused({ onBack }: { onBack: () => void }) {
  return (
    <AuthScreenLayout
      description={AGE_REFUSAL_MESSAGE}
      eyebrow="Create account"
      onBack={onBack}
      title="Sign-up isn’t available"
    >
      <button
        className={`${styles.primaryButton} auth-primary-button`}
        onClick={onBack}
        type="button"
      >
        Back to sign in
      </button>
    </AuthScreenLayout>
  )
}

export function RegisterScreen() {
  const { navigate } = useChoreSync()
  const [refused, setRefused] = useState(wasAgeRefused)
  if (refused) return <SignUpRefused onBack={() => navigate("login")} />
  return <RegisterForm onRefused={() => setRefused(true)} />
}

function RegisterForm({ onRefused }: { onRefused: () => void }) {
  const { navigate, redirect } = useChoreSync()
  const { register, features } = useAuth()
  const joinLink = useOptionalJoinLink()
  const joiningHousehold = joinLink?.pending ? joinLink.householdName : null
  const fromInvite = Boolean(joinLink?.pending)
  // Usage analytics: opening sign-up starts it (fire-and-forget).
  useEffect(() => {
    trackAuthStart()
  }, [])
  const [form, setForm] = useState<Form>(() => {
    const draft = readAuthDraft<{ name: string; email: string }>("register")
    return { name: draft.name ?? "", email: draft.email ?? "", password: "", confirm: "" }
  })
  const [fieldErrors, setFieldErrors] = useState<Partial<Record<FieldKey, string>>>({})
  const [error, setError] = useState("")
  useClearOnReconnect(error, () => setError(""))
  const [termsAccepted, setTermsAccepted] = useState(false)
  const [termsError, setTermsError] = useState("")
  // Only ever in this form's memory: not in the draft, storage, a URL or analytics.
  const [born, setBorn] = useState(NO_BIRTH_MONTH)
  const [bornError, setBornError] = useState<string | null>(null)
  const [isSubmitting, setIsSubmitting] = useState(false)
  const [duplicateRegistration, setDuplicateRegistration] = useState(false)
  const { containerRef, focusError } = useFocusOnError()

  // Name and email survive moving between screens (in memory only); passwords never leave the form.
  useEffect(() => {
    saveAuthDraft("register", { name: form.name, email: form.email })
  }, [form.name, form.email])

  const handleSubmit = async (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    if (isSubmitting) return
    setError("")
    setDuplicateRegistration(false)

    const errors = validate(form)
    const bornIn = toBirthMonth(born)
    const termsMissing = !termsAccepted
    setBornError(bornIn ? null : BIRTH_MONTH_MESSAGE)
    setFieldErrors(errors)
    setTermsError(termsMissing ? TERMS_MESSAGE : "")
    if (Object.keys(errors).length > 0 || !bornIn || termsMissing) {
      focusError()
      return
    }

    setIsSubmitting(true)
    try {
      const authenticatedUser = await register({
        displayName: form.name.trim(),
        email: form.email.trim(),
        password: form.password,
        termsAccepted: true,
        privacyPolicyAcknowledged: true,
        bornIn,
      })
      clearAuthDraft("register")
      redirect(authenticatedUser.emailVerified ? "welcome" : "verify-email")
    } catch (cause) {
      if (ageRefusal(cause)) {
        clearAuthDraft("register")
        onRefused()
        return
      }
      const serverFieldErrors = registerFieldErrors(cause)
      if (Object.keys(serverFieldErrors).length > 0) {
        setFieldErrors(serverFieldErrors)
      } else if (isBirthMonthError(cause)) {
        setBornError(BIRTH_MONTH_MESSAGE)
      } else if (cause instanceof ApiError) {
        setError(cause.message)
        setDuplicateRegistration(cause.status === 409)
      } else setError("Unable to create your account. Please try again.")
      focusError()
    } finally {
      setIsSubmitting(false)
    }
  }

  const update = (key: FieldKey, value: string) => {
    setForm((current) => ({ ...current, [key]: value }))
    if (fieldErrors[key]) {
      setFieldErrors((current) => {
        const next = { ...current }
        delete next[key]
        return next
      })
    }
  }

  const backToInvite = () => navigate("join-link")

  return (
    <AuthScreenLayout
      backLabel={fromInvite ? "Back to invite" : undefined}
      tagline
      description={
        joiningHousehold
          ? `Create an account to join ${joiningHousehold}.`
          : "A few details to get your household started on a smoother routine."
      }
      eyebrow="Make room for easier days"
      onBack={fromInvite ? backToInvite : () => navigate("login")}
      title="Create account"
      footer={
        <>
          Already have an account?
          <button className={styles.textButton} onClick={() => navigate("login")} type="button">
            Sign in
          </button>
        </>
      }
    >
      {features.google && (
        <>
          <GoogleSignInButton className={styles.googleButton} />
          <div className={styles.divider}>or sign up with email</div>
        </>
      )}

      <form
        className="contents"
        noValidate
        onSubmit={(event) => void handleSubmit(event)}
        ref={containerRef}
      >
        <div className={styles.fields}>
          {fields.map(({ key, label, placeholder, type, autoComplete, hint }) => {
            const fieldError = fieldErrors[key]
            const hintId = hint ? `register-${key}-hint` : null
            const errorId = fieldError ? `register-${key}-error` : null
            const describedBy = [hintId, errorId].filter(Boolean).join(" ") || undefined
            const inputProps = {
              "aria-describedby": describedBy,
              "aria-invalid": fieldError ? true : undefined,
              // Marked for assistive tech and the browser; noValidate keeps our own checks in charge.
              "aria-required": true,
              required: true,
              autoComplete,
              className: styles.input,
              id: `register-${key}`,
              name: key,
              onChange: (event: React.ChangeEvent<HTMLInputElement>) =>
                update(key, event.target.value),
              placeholder,
              value: form[key],
            }
            return (
              <div className={styles.field} key={key}>
                <label className={styles.label} htmlFor={`register-${key}`}>
                  {label}
                </label>
                {type === "password" ? (
                  <PasswordInput {...inputProps} toggleClassName={styles.passwordToggle} />
                ) : (
                  <input {...inputProps} type={type} />
                )}
                {hint && (
                  <p className={styles.fieldHint} id={hintId ?? undefined}>
                    {hint}
                  </p>
                )}
                {fieldError && (
                  <p className={styles.fieldError} id={errorId ?? undefined}>
                    {fieldError}
                  </p>
                )}
              </div>
            )
          })}
          <BirthMonthFields
            classNames={{
              group: styles.field,
              legend: styles.label,
              select: styles.input,
              error: `${styles.fieldError} mt-[7px]`,
            }}
            error={bornError}
            onChange={(value) => {
              setBorn(value)
              setBornError(null)
            }}
            value={born}
          />
        </div>

        {error && (
          <div className={`${styles.error} mt-4`} role="alert" tabIndex={-1}>
            <p>{error}</p>
            {duplicateRegistration && (
              <div className={styles.duplicateActions}>
                <button
                  className={styles.textButton}
                  onClick={() => {
                    handOffEmail(form.email.trim())
                    navigate("login")
                  }}
                  type="button"
                >
                  Sign in
                </button>
                <button
                  className={styles.textButton}
                  onClick={() => {
                    handOffEmail(form.email.trim())
                    navigate("forgot-password")
                  }}
                  type="button"
                >
                  Forgot password
                </button>
              </div>
            )}
          </div>
        )}

        <div className={styles.consent}>
          <label className={styles.consentLabel}>
            {/* A 44px hit area around the 19px box, without moving the text. */}
            <span className={styles.checkboxHit}>
              <input
                aria-describedby={termsError ? "register-terms-error" : undefined}
                aria-invalid={termsError ? true : undefined}
                aria-required="true"
                checked={termsAccepted}
                className={styles.checkbox}
                onChange={(event) => {
                  setTermsAccepted(event.target.checked)
                  if (event.target.checked) setTermsError("")
                }}
                required
                type="checkbox"
              />
            </span>
            <span>
              I agree to the{" "}
              <a
                aria-label="Terms of Service (opens in a new tab)"
                className={styles.legalLink}
                href={getLegalDocumentUrl("/terms", "register")}
                rel="noopener noreferrer"
                target="_blank"
              >
                Terms of Service
              </a>{" "}
              and acknowledge the{" "}
              <a
                aria-label="Privacy Policy (opens in a new tab)"
                className={styles.legalLink}
                href={getLegalDocumentUrl("/privacy", "register")}
                rel="noopener noreferrer"
                target="_blank"
              >
                Privacy Policy
              </a>
            </span>
          </label>
          {termsError && (
            <p
              className={`${styles.error} mt-3`}
              id="register-terms-error"
              role="alert"
              tabIndex={-1}
            >
              {termsError}
            </p>
          )}
        </div>
        <div className={styles.actionSpace}>
          <button
            className={`${styles.primaryButton} auth-primary-button`}
            disabled={isSubmitting}
            type="submit"
          >
            {isSubmitting ? "Creating account…" : "Create account"}
          </button>
        </div>
      </form>
    </AuthScreenLayout>
  )
}
