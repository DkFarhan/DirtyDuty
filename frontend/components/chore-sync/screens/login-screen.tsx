"use client"

import { useEffect, useState } from "react"
import { trackAuthStart } from "@/lib/analytics"
import { ApiError } from "@/lib/auth/api"
import { useAuth } from "@/lib/auth/auth-context"
import {
  clearAuthDraft,
  clearHandedOffEmail,
  readAuthDraft,
  readHandedOffEmail,
  saveAuthDraft,
} from "@/lib/auth/auth-draft"
import { readLastSignIn } from "@/lib/auth/last-sign-in"
import { useChoreSync } from "@/lib/chore-sync/store"
import { useFocusOnError } from "@/lib/forms/use-focus-on-error"
import { PasswordInput } from "@/components/ui/password-input"
import { useClearOnReconnect } from "@/lib/connection"
import { GoogleSignInButton } from "../google-sign-in-button"
import { AuthScreenLayout } from "./auth-screen-layout"
import styles from "./auth-screens.module.css"

const LAST_USED = "Last used"

export function LoginScreen() {
  const { navigate, redirect } = useChoreSync()
  const { login, authNotice, dismissAuthNotice, features, completeGoogleLink } = useAuth()
  const [email, setEmail] = useState(() => readAuthDraft<{ email: string }>("login").email ?? "")
  const [password, setPassword] = useState("")
  const [error, setError] = useState("")
  useClearOnReconnect(error, () => setError(""))
  const [isSubmitting, setIsSubmitting] = useState(false)
  const [googleLinkRequired, setGoogleLinkRequired] = useState(false)
  const [oauthMessage, setOauthMessage] = useState("")
  const [linkBusy, setLinkBusy] = useState(false)
  const { containerRef, focusError } = useFocusOnError()
  // Read once, on opening. Safe in the first render: this screen only shows after the session
  // check, never in the server's HTML. With one way to sign in, the badge would say nothing.
  const [lastSignIn] = useState(readLastSignIn)
  const lastUsed = features.google ? lastSignIn : null

  // The email survives moving between screens (in memory only); the password never leaves the form.
  useEffect(() => saveAuthDraft("login", { email }), [email])

  useEffect(() => {
    const prefillEmail = readHandedOffEmail()
    if (prefillEmail) {
      setEmail(prefillEmail)
      clearHandedOffEmail()
    }
    const params = new URLSearchParams(window.location.search)
    const authResult = params.get("auth")
    if (authResult === "google-link-required") {
      setGoogleLinkRequired(true)
      setOauthMessage(
        "An account already exists for this Google email. Sign in with your password to link Google.",
      )
    } else if (authResult === "google-error") {
      setOauthMessage("Google sign-in was not completed. Please try again.")
    }
    if (authResult) {
      params.delete("auth")
      const query = params.toString()
      window.history.replaceState(
        { ...window.history.state, ddScreen: "login" },
        "",
        query ? `${window.location.pathname}?${query}` : window.location.pathname,
      )
    }
  }, [])

  const linkGoogle = async () => {
    if (linkBusy) return
    setLinkBusy(true)
    setError("")
    try {
      await completeGoogleLink(password)
      clearAuthDraft("login")
      redirect("welcome")
    } catch (cause) {
      setError(
        cause instanceof ApiError && cause.status === 429
          ? "Too many sign-in attempts. Please wait and try again, or reset your password."
          : cause instanceof ApiError
            ? cause.message
            : "Unable to link Google. Please try again.",
      )
    } finally {
      setLinkBusy(false)
    }
  }

  const handleSubmit = async (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    if (isSubmitting) return
    setError("")
    setIsSubmitting(true)

    try {
      const authenticatedUser = await login(email, password)
      clearAuthDraft("login")
      redirect(authenticatedUser.emailVerified ? "welcome" : "verify-email")
    } catch (cause) {
      if (cause instanceof ApiError) setError(cause.message)
      else setError("Unable to sign in. Please try again.")
      focusError()
    } finally {
      setIsSubmitting(false)
    }
  }

  return (
    <AuthScreenLayout
      tagline
      description="Sign in to pick up where your household left off."
      eyebrow="Welcome home"
      footer={
        <>
          Don&apos;t have an account?
          <button className={styles.textButton} onClick={() => navigate("register")} type="button">
            Sign up
          </button>
        </>
      }
      title="Welcome back"
    >
      {oauthMessage && (
        <p className={styles.warning} role="status">
          {oauthMessage}
        </p>
      )}
      {authNotice && (
        <div className={styles.notice} role="status">
          <div className="flex items-start justify-between gap-3">
            <span>{authNotice}</span>
            <button
              aria-label="Dismiss message"
              className={styles.dismissButton}
              onClick={dismissAuthNotice}
              type="button"
            >
              ×
            </button>
          </div>
        </div>
      )}
      {/* Sign-in is the app's landing screen, so opening it says nothing: starting to use the form
          (or Google below) is what counts as starting to sign in, for usage analytics. */}
      <form
        className="contents"
        noValidate
        onFocusCapture={trackAuthStart}
        onSubmit={(event) => void handleSubmit(event)}
        ref={containerRef}
      >
        <div className={styles.formStack}>
          <div className={`${styles.field} ${styles.badgedField}`}>
            <label className={styles.label} htmlFor="login-email">
              Email
            </label>
            {lastUsed === "email" && (
              <span className={`${styles.lastUsed} ${styles.lastUsedEmail}`} id="login-last-used">
                {LAST_USED}
              </span>
            )}
            <input
              aria-describedby={lastUsed === "email" ? "login-last-used" : undefined}
              autoComplete="email"
              className={styles.input}
              id="login-email"
              name="email"
              onChange={(event) => setEmail(event.target.value)}
              placeholder="you@example.com"
              type="email"
              value={email}
            />
          </div>
          <div className={styles.field}>
            <label className={styles.label} htmlFor="login-password">
              Password
            </label>
            <PasswordInput
              autoComplete="current-password"
              className={styles.input}
              id="login-password"
              name="password"
              onChange={(event) => setPassword(event.target.value)}
              placeholder="Enter your password"
              toggleClassName={styles.passwordToggle}
              value={password}
            />
          </div>
          {(features.passwordReset || features.emailVerification) && (
            <div className={styles.forgotLinkRow}>
              <button
                className={styles.textButton}
                onClick={() => navigate("forgot-password")}
                type="button"
              >
                Forgot password?
              </button>
            </div>
          )}
        </div>

        {error && (
          <p className={styles.error} role="alert" tabIndex={-1}>
            {error}
          </p>
        )}

        <div className={styles.actionSpace}>
          <button
            className={`${styles.primaryButton} auth-primary-button`}
            disabled={isSubmitting}
            type="submit"
          >
            {isSubmitting ? "Signing in…" : "Sign in"}
          </button>
        </div>
      </form>

      {googleLinkRequired && (
        <div className={styles.inlinePanel}>
          <h2 className={styles.panelTitle}>Link your Google account</h2>
          <p className={styles.supportingText}>
            Confirm the password for your existing account before connecting Google.
          </p>
          <button
            className={`${styles.secondaryButton} mt-3`}
            disabled={linkBusy || !password}
            onClick={() => void linkGoogle()}
            type="button"
          >
            {linkBusy ? "Linking Google…" : "Sign in and link Google"}
          </button>
        </div>
      )}

      {features.google && (
        <>
          <div className={styles.divider}>or continue with</div>
          <div className="contents" onClickCapture={trackAuthStart}>
            <GoogleSignInButton
              badge={
                lastUsed === "google"
                  ? { text: LAST_USED, className: `${styles.lastUsed} ${styles.lastUsedGoogle}` }
                  : undefined
              }
              className={styles.googleButton}
            />
          </div>
        </>
      )}
    </AuthScreenLayout>
  )
}
