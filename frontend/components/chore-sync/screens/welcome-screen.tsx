"use client"

import { useChoreSync } from "@/lib/chore-sync/store"
import { useAuth } from "@/lib/auth/auth-context"
import { BrandHeader } from "@/components/brand/brand-header"
import { ArrowRight, HousePlus, Link2, LogOut, ShieldCheck } from "lucide-react"
import { useEffect, useState } from "react"
import { householdApi, type HouseholdRemoval } from "@/lib/household/api"
import styles from "./setup-screens.module.css"

/** "You were removed from Maple Street", or without a name to show, "…from the household". */
export function removedTitle(removal: HouseholdRemoval) {
  const name = removal.householdName?.trim()
  return name ? `You were removed from ${name}` : "You were removed from the household"
}

export function WelcomeScreen() {
  const { navigate, redirect, clearAccountDeletion } = useChoreSync()
  const { logout } = useAuth()
  const [loggingOut, setLoggingOut] = useState(false)
  const [error, setError] = useState<string | null>(null)
  // Someone removed from their household is told so (F67) instead of the first-run welcome.
  // "pending" until the server answers; a failure falls back to the welcome.
  const [removal, setRemoval] = useState<HouseholdRemoval | null | "pending">("pending")

  useEffect(() => {
    let current = true
    householdApi
      .removal()
      .then((result) => {
        if (current) setRemoval(result?.householdName !== undefined ? result : null)
      })
      .catch(() => {
        if (current) setRemoval(null)
      })
    return () => {
      current = false
    }
  }, [])

  const handleLogout = async () => {
    setLoggingOut(true)
    setError(null)
    try {
      await logout()
      clearAccountDeletion()
      redirect("login")
    } catch {
      setError("Unable to sign out. Please try again.")
      setLoggingOut(false)
    }
  }

  return (
    <main className={styles.page}>
      <div className={styles.shell}>
        <BrandHeader
          end={
            <button
              className={styles.signOutButton}
              disabled={loggingOut}
              onClick={handleLogout}
              type="button"
            >
              <LogOut aria-hidden="true" size={16} />
              {loggingOut ? "Signing out…" : "Sign out"}
            </button>
          }
        />
        <section aria-busy={removal === "pending"} className={styles.welcomeContent}>
          {removal === "pending" ? null : removal ? (
            <>
              <div className={styles.intro}>
                <h1 className={styles.title}>{removedTitle(removal)}</h1>
                <p className={styles.description}>
                  You can join another household with an invite link or start your&nbsp;own.
                </p>
              </div>
              <div className={styles.choiceGrid}>
                <button
                  className={`${styles.choiceCard} ${styles.featuredChoice}`}
                  onClick={() => navigate("join-household")}
                  type="button"
                >
                  <span className={styles.choiceIcon}>
                    <Link2 aria-hidden="true" size={20} />
                  </span>
                  <span className={styles.choiceTitle}>
                    Join with a link <ArrowRight aria-hidden="true" size={18} />
                  </span>
                  <span className={styles.choiceText}>Use an invite link from a housemate.</span>
                </button>
                <button
                  className={styles.choiceCard}
                  onClick={() => navigate("create-household")}
                  type="button"
                >
                  <span className={styles.choiceIcon}>
                    <HousePlus aria-hidden="true" size={21} />
                  </span>
                  <span className={styles.choiceTitle}>
                    Create a household <ArrowRight aria-hidden="true" size={18} />
                  </span>
                  <span className={styles.choiceText}>Start fresh and invite your housemates.</span>
                </button>
              </div>
            </>
          ) : (
            <>
              <div className={styles.intro}>
                <p className={styles.eyebrow}>A better rhythm at home</p>
                <h1 className={styles.title}>Welcome!</h1>
                <p className={styles.description}>
                  Let&apos;s set up your household. You can create a new one or join an existing one
                  with an invite&nbsp;link.
                </p>
              </div>
              <div className={styles.choiceGrid}>
                <button
                  className={`${styles.choiceCard} ${styles.featuredChoice}`}
                  onClick={() => navigate("create-household")}
                  type="button"
                >
                  <span className={styles.choiceIcon}>
                    <HousePlus aria-hidden="true" size={21} />
                  </span>
                  <span className={styles.choiceTitle}>
                    Create a household <ArrowRight aria-hidden="true" size={18} />
                  </span>
                  <span className={styles.choiceText}>Start fresh and invite your housemates.</span>
                </button>
                <button
                  className={styles.choiceCard}
                  onClick={() => navigate("join-household")}
                  type="button"
                >
                  <span className={styles.choiceIcon}>
                    <Link2 aria-hidden="true" size={20} />
                  </span>
                  <span className={styles.choiceTitle}>
                    Join a household <ArrowRight aria-hidden="true" size={18} />
                  </span>
                  <span className={styles.choiceText}>Join with a link from a housemate.</span>
                </button>
              </div>
            </>
          )}
          {error && (
            <p className={styles.error} role="alert">
              {error}
            </p>
          )}
          <button
            className={styles.accountLink}
            onClick={() => navigate("privacy-security")}
            type="button"
          >
            <ShieldCheck aria-hidden="true" size={19} />
            <span>Account &amp; Privacy</span>
            <ArrowRight aria-hidden="true" size={16} />
          </button>
        </section>
      </div>
    </main>
  )
}
