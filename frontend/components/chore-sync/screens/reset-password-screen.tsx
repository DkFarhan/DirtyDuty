"use client"

import { useEffect, useRef, useState } from "react"
import { ApiError, api } from "@/lib/auth/api"
import { useAuth } from "@/lib/auth/auth-context"
import { useChoreSync } from "@/lib/chore-sync/store"
import { useFocusOnError } from "@/lib/forms/use-focus-on-error"
import { PasswordInput } from "@/components/ui/password-input"
import { useClearOnReconnect } from "@/lib/connection"
import { AuthScreenLayout } from "./auth-screen-layout"
import styles from "./auth-screens.module.css"

/** The reset link's token, kept for this tab once it is out of the address bar. */
const RESET_TOKEN_STORAGE_KEY = "password-reset-token"

/** As lib/auth/api words a 400 from the reset endpoint. */
const INVALID_LINK_MESSAGE = "This reset link is invalid or expired. Request a new one."

/**
 * checking: asking the server whether the link still works. valid: show the form. invalid: the
 * link is used, expired or missing. unknown: the check itself failed (offline, rate limited), so
 * show the form and let the reset answer for itself.
 */
type LinkState = "checking" | "valid" | "invalid" | "unknown"

function readStoredToken() {
  try {
    return window.sessionStorage.getItem(RESET_TOKEN_STORAGE_KEY) ?? ""
  } catch {
    return ""
  }
}

function storeToken(token: string | null) {
  try {
    if (token) window.sessionStorage.setItem(RESET_TOKEN_STORAGE_KEY, token)
    else window.sessionStorage.removeItem(RESET_TOKEN_STORAGE_KEY)
  } catch {
    // Storage blocked: the link just won't survive a reload.
  }
}

export function ResetPasswordScreen() {
  const { finishForm, navigate } = useChoreSync()
  const { confirmPasswordReset } = useAuth()

  const tokenInitialized = useRef(false)

  const [token, setToken] = useState("")
  const [linkState, setLinkState] = useState<LinkState>("checking")
  const [password, setPassword] = useState("")
  const [confirm, setConfirm] = useState("")
  const [error, setError] = useState("")
  useClearOnReconnect(error, () => setError(""))
  const [busy, setBusy] = useState(false)
  const [complete, setComplete] = useState(false)
  const { containerRef, focusError } = useFocusOnError()

  useEffect(() => {
    if (tokenInitialized.current) return
    tokenInitialized.current = true

    const hash = window.location.hash.startsWith("#")
      ? window.location.hash.slice(1)
      : window.location.hash
    // A link just opened always wins over one kept from earlier in this tab.
    const urlToken = new URLSearchParams(hash).get("token") ?? ""
    const resetToken = urlToken || readStoredToken()
    if (urlToken) {
      storeToken(urlToken)
      // Out of the address bar (and history), so it isn't shared or synced by accident.
      window.history.replaceState(
        { ...window.history.state, ddScreen: "reset-password" },
        "",
        `${window.location.pathname}${window.location.search}`,
      )
    }

    if (!resetToken) {
      setLinkState("invalid")
      return
    }
    setToken(resetToken)
    api
      .post<{ valid: boolean }>("/api/auth/password-reset/check", { token: resetToken })
      .then((result) => {
        if (result?.valid === true) setLinkState("valid")
        else {
          storeToken(null)
          setLinkState("invalid")
        }
      })
      .catch(() => setLinkState("unknown"))
  }, [])

  const submit = async (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    if (busy) return

    setError("")

    if (!token) {
      setLinkState("invalid")
      return
    }

    if (password !== confirm) {
      setError("Passwords do not match.")
      focusError()
      return
    }

    if (password.length < 12 || password.length > 128) {
      setError("Password must be between 12 and 128 characters.")
      focusError()
      return
    }

    setBusy(true)

    try {
      await confirmPasswordReset(token, password)

      storeToken(null)
      setToken("")
      setPassword("")
      setConfirm("")
      setComplete(true)
    } catch (cause) {
      if (cause instanceof ApiError && cause.message === INVALID_LINK_MESSAGE) {
        storeToken(null)
        setLinkState("invalid")
        return
      }
      setError(
        cause instanceof ApiError
          ? cause.message
          : "Unable to reset your password. Please request a new link.",
      )
      focusError()
    } finally {
      setBusy(false)
    }
  }

  const backToSignIn = () => (complete ? finishForm("login") : navigate("login"))

  if (linkState === "invalid" && !complete) {
    return (
      <AuthScreenLayout
        description={INVALID_LINK_MESSAGE}
        eyebrow="Account security"
        onBack={backToSignIn}
        title="This link has expired"
      >
        <div className={styles.actionSpace}>
          <button
            className={styles.primaryButton}
            onClick={() => navigate("forgot-password")}
            type="button"
          >
            Send a new link
          </button>
        </div>
      </AuthScreenLayout>
    )
  }

  return (
    <AuthScreenLayout
      description={
        complete
          ? "Your account is secure with its new password."
          : "Choose a strong password you have not used for this account before."
      }
      eyebrow={complete ? "Account secured" : "Account security"}
      onBack={backToSignIn}
      title={complete ? "Password updated" : "Choose a new password"}
    >
      {complete ? (
        <>
          <div className={styles.successMark} aria-hidden="true">
            ✓
          </div>
          <p className={styles.supportingText} role="status">
            Your password has been changed. You can now sign in with it.
          </p>
          <div className={styles.actionSpace}>
            <button className={styles.primaryButton} onClick={backToSignIn} type="button">
              Sign in
            </button>
          </div>
        </>
      ) : linkState === "checking" ? (
        <p className={styles.supportingText} role="status">
          Checking your reset link…
        </p>
      ) : (
        <form
          className="contents"
          noValidate
          onSubmit={(event) => void submit(event)}
          ref={containerRef}
        >
          <div className={styles.fields}>
            <div className={styles.field}>
              <label className={styles.label} htmlFor="reset-new-password">
                New password
              </label>
              <PasswordInput
                autoComplete="new-password"
                className={styles.input}
                id="reset-new-password"
                name="newPassword"
                onChange={(event) => setPassword(event.target.value)}
                toggleClassName={styles.passwordToggle}
                value={password}
              />
            </div>
            <div className={styles.field}>
              <label className={styles.label} htmlFor="reset-confirm-password">
                Confirm new password
              </label>
              <PasswordInput
                autoComplete="new-password"
                className={styles.input}
                id="reset-confirm-password"
                name="confirmPassword"
                onChange={(event) => setConfirm(event.target.value)}
                toggleClassName={styles.passwordToggle}
                value={confirm}
              />
            </div>
          </div>

          {error && (
            <p className={`${styles.error} mt-4`} role="alert" tabIndex={-1}>
              {error}
            </p>
          )}

          <div className={styles.actionSpace}>
            <button
              className={styles.primaryButton}
              disabled={busy || !token || !password || !confirm}
              type="submit"
            >
              {busy ? "Updating…" : "Update password"}
            </button>
          </div>
        </form>
      )}
    </AuthScreenLayout>
  )
}
