"use client"

import { useEffect, useState } from "react"
import { ArrowRight, UserRound } from "lucide-react"
import { ApiError } from "@/lib/auth/api"
import { useAuth } from "@/lib/auth/auth-context"
import { useChoreSync } from "@/lib/chore-sync/store"
import { profileApi } from "@/lib/profile/api"
import { BrandHeader } from "@/components/brand/brand-header"
import { useClearOnReconnect } from "@/lib/connection"
import styles from "./setup-screens.module.css"

export function DisplayNamePersonalizationScreen() {
  const { user, completeDisplayNamePersonalization } = useAuth()
  const { redirect } = useChoreSync()
  const [displayName, setDisplayName] = useState(user?.displayName ?? "")
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState("")
  useClearOnReconnect(error, () => setError(""))

  useEffect(() => {
    setDisplayName(user?.displayName ?? "")
    setError("")
  }, [user?.userId, user?.displayName])

  const continueWithName = async (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    if (busy) return

    const trimmedName = displayName.trim()
    // The same 2–100 rule as registration and the server.
    if (trimmedName.length < 2 || trimmedName.length > 100) {
      setError("Display name must be between 2 and 100 characters.")
      return
    }

    setBusy(true)
    setError("")
    try {
      const profile = await profileApi.update({ displayName: trimmedName })
      completeDisplayNamePersonalization(profile.displayName)
      redirect("welcome")
    } catch (cause) {
      setError(
        cause instanceof ApiError
          ? cause.message
          : "Unable to save your display name. Please try again.",
      )
    } finally {
      setBusy(false)
    }
  }

  return (
    <main className={styles.page}>
      <div className={styles.shell}>
        <BrandHeader />
        <section className={styles.personalizationContent}>
          <div className={styles.personalizationCard}>
            <div className={styles.personalizationIcon}>
              <UserRound aria-hidden="true" size={27} strokeWidth={1.8} />
            </div>
            <p className={styles.eyebrow}>A little about you</p>
            <h1 className={styles.title}>What should your housemates call you?</h1>
            <p className={styles.description}>
              Choose the name your housemates will see when sharing chores and managing your
              household.
            </p>

            <form
              className={styles.personalizationActions}
              onSubmit={(event) => void continueWithName(event)}
            >
              <label className={styles.field} htmlFor="personalized-display-name">
                Display name
                <input
                  autoComplete="name"
                  className={styles.input}
                  disabled={busy}
                  id="personalized-display-name"
                  maxLength={100}
                  onChange={(event) => {
                    setDisplayName(event.target.value)
                    setError("")
                  }}
                  required
                  value={displayName}
                />
              </label>
              <p className={styles.helper}>You can change this later in your profile.</p>
              {error && (
                <p className={styles.error} role="alert">
                  {error}
                </p>
              )}
              <button
                className={styles.primaryButton}
                disabled={busy || displayName.trim().length < 2 || displayName.trim().length > 100}
                type="submit"
              >
                {busy ? "Saving…" : "Continue"}
                <ArrowRight aria-hidden="true" size={17} />
              </button>
            </form>
          </div>
        </section>
      </div>
    </main>
  )
}
