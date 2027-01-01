"use client"

import { useCallback, useEffect, useRef, useState } from "react"
import { House, Users } from "lucide-react"
import { BrandHeader } from "@/components/brand/brand-header"
import { ApiError } from "@/lib/auth/api"
import { useAuth } from "@/lib/auth/auth-context"
import { useChoreSync } from "@/lib/chore-sync/store"
import { householdApi, type HouseholdLinkPreview } from "@/lib/household/api"
import { useHouseholds } from "@/lib/household/household-context"
import { useJoinLink } from "@/lib/household/join-link-context"
import { useRetryOnReturn } from "@/lib/use-retry-on-return"
import { AppShellLoading } from "../app-shell-status"
import styles from "./setup-screens.module.css"

type Phase =
  | { kind: "loading" }
  | { kind: "preview"; preview: HouseholdLinkPreview }
  | { kind: "joining"; preview: HouseholdLinkPreview | null }
  | { kind: "already"; householdId: string; householdName: string }
  | { kind: "invalid" }
  | { kind: "error"; message: string; preview: HouseholdLinkPreview | null }

function isInvalidLink(cause: unknown) {
  return cause instanceof ApiError && cause.status === 404
}

function errorMessage(cause: unknown) {
  if (cause instanceof ApiError && cause.status === 429) {
    return "Too many attempts. Please wait a moment and try again."
  }
  return "Something went wrong. Check your connection and try again."
}

function memberCountLabel(count: number) {
  return `${count} ${count === 1 ? "member" : "members"}`
}

/**
 * /join/<token>: J1 signed out, J2 signed in, J3 already in, J4 doesn't work. After joining (J5)
 * the person lands on Home with a welcome toast.
 */
export function JoinLinkScreen() {
  const { finishForm, navigate, redirect } = useChoreSync()
  const { user, isAuthenticated, isLoading: authLoading, logout } = useAuth()
  const { refresh, selectHousehold } = useHouseholds()
  const {
    pending,
    malformed,
    loaded,
    joinAfterSignIn,
    waitForConfirmation,
    finish,
    showWelcome,
    rememberHouseholdName,
  } = useJoinLink()
  const [phase, setPhase] = useState<Phase>({ kind: "loading" })
  const [switching, setSwitching] = useState(false)
  const autoJoinStarted = useRef<string | null>(null)
  const previewStarted = useRef<string | null>(null)
  const token = pending?.token ?? null

  const join = useCallback(
    async (preview: HouseholdLinkPreview | null) => {
      if (!token) return
      setPhase({ kind: "joining", preview })
      try {
        const result = await householdApi.joinByLink(token)
        await refresh().catch(() => undefined)
        selectHousehold(result.household.id)
        if (result.alreadyMember) {
          setPhase({
            kind: "already",
            householdId: result.household.id,
            householdName: result.household.name,
          })
          return
        }
        finish()
        showWelcome(result.household.name)
        finishForm("dashboard", { through: "join-household" })
      } catch (cause) {
        if (isInvalidLink(cause)) setPhase({ kind: "invalid" })
        else setPhase({ kind: "error", message: errorMessage(cause), preview })
      }
    },
    [finish, finishForm, refresh, selectHousehold, showWelcome, token],
  )

  /** {@link thenJoin}: they signed in to join, so a non-member is joined straight after. */
  const loadPreview = useCallback(
    async (thenJoin = false) => {
      if (!token) return
      setPhase({ kind: "loading" })
      try {
        const preview = await householdApi.previewLink(token)
        rememberHouseholdName(preview.householdName)
        if (preview.alreadyMember && preview.householdId) {
          // Signed in and already in: say so now, not after a tap on Join.
          setPhase({
            kind: "already",
            householdId: preview.householdId,
            householdName: preview.householdName,
          })
          return
        }
        if (thenJoin) {
          void join(preview)
          return
        }
        setPhase({ kind: "preview", preview })
      } catch (cause) {
        if (isInvalidLink(cause)) setPhase({ kind: "invalid" })
        else setPhase({ kind: "error", message: errorMessage(cause), preview: null })
      }
    },
    [join, rememberHouseholdName, token],
  )

  // Only the look at the link: joining again is a tap.
  const previewFailed = phase.kind === "error" && phase.preview === null && !pending?.autoJoin
  useRetryOnReturn(previewFailed, () => loadPreview())

  // The latest callbacks, so the effect below runs only when the link or sign-in state changes,
  // not whenever the household list refreshes.
  const actions = useRef({ join, loadPreview, redirect })
  useEffect(() => {
    actions.current = { join, loadPreview, redirect }
  })

  const autoJoin = pending?.autoJoin === true
  useEffect(() => {
    // Wait for sign-in state: it decides between preview and join, and the first anonymous
    // request sets up the session the preview's CSRF token belongs to.
    if (!loaded || authLoading) return
    // The screen says it can't be an invite; there's nothing to load.
    if (malformed) return
    if (!token) {
      // Joined, finished, or nothing to join (the link was cleared in another tab).
      if (!autoJoinStarted.current) actions.current.redirect("welcome")
      return
    }
    if (isAuthenticated && autoJoin) {
      // They signed up or signed in to join: do it for them, once, after the preview has said
      // whether they're already in (then there's nothing to join).
      if (autoJoinStarted.current === token) return
      autoJoinStarted.current = token
      void actions.current.loadPreview(true)
      return
    }
    // Signed out, or signed in and waiting for a tap (also after "Switch account"). Once per link
    // and sign-in state: an effect re-run (React dev mode runs it twice) mustn't send a second
    // preview alongside the first.
    const previewKey = `${token}:${isAuthenticated}`
    if (previewStarted.current === previewKey) return
    previewStarted.current = previewKey
    void actions.current.loadPreview()
  }, [authLoading, autoJoin, isAuthenticated, loaded, malformed, token])

  const leaveTo = (screen: "welcome" | "join-household" | "dashboard") => {
    finish()
    navigate(screen)
  }

  const switchAccount = async () => {
    setSwitching(true)
    waitForConfirmation()
    try {
      await logout()
    } finally {
      setSwitching(false)
    }
  }

  if (!loaded || authLoading || (phase.kind === "loading" && !malformed)) return <AppShellLoading />

  if (phase.kind === "already") {
    return (
      <JoinLayout
        description="Everything’s where you left it."
        eyebrow="Already in"
        title={`You’re already in ${phase.householdName}.`}
      >
        <div className={`${styles.joinActions} ${styles.joinActionsSpaced}`}>
          <button
            className={styles.primaryButton}
            onClick={async () => {
              // The list may not have this household yet (it was loaded before sign-in), and a
              // selection it doesn't have is ignored: refresh first, as joining does.
              await refresh().catch(() => undefined)
              selectHousehold(phase.householdId)
              leaveTo("dashboard")
            }}
            type="button"
          >
            Go to Home
          </button>
        </div>
      </JoinLayout>
    )
  }

  if (malformed || phase.kind === "invalid" || phase.kind === "loading") {
    return (
      <JoinLayout
        description="Ask a housemate to send you a new invite link."
        eyebrow="Invite link"
        title="This invite isn’t valid anymore."
      >
        <div className={styles.joinActions}>
          <button className={styles.primaryButton} onClick={() => leaveTo("welcome")} type="button">
            Go to DirtyDuty
          </button>
        </div>
      </JoinLayout>
    )
  }

  const preview = phase.kind === "preview" ? phase.preview : phase.preview
  const householdName = preview?.householdName ?? "this household"
  const busy = phase.kind === "joining"

  return (
    <JoinLayout
      description="You’ve been invited to share chores in this household."
      eyebrow="You’re invited"
      title={preview?.householdName ?? (busy ? "Joining…" : "Invite link")}
    >
      {preview && (
        <div className={styles.joinFacts}>
          <p className={styles.joinFact}>
            <Users aria-hidden="true" size={17} />
            {memberCountLabel(preview.activeMemberCount)}
          </p>
          <p className={styles.joinFact}>
            <House aria-hidden="true" size={17} />
            You’ll join as a member
          </p>
        </div>
      )}
      {phase.kind === "error" && (
        <p className={styles.error} role="alert">
          {phase.message}
        </p>
      )}
      {isAuthenticated ? (
        <>
          <div className={styles.joinActions}>
            <button
              className={styles.primaryButton}
              disabled={busy}
              onClick={() => void (preview ? join(preview) : loadPreview())}
              type="button"
            >
              {busy ? "Joining…" : preview ? `Join ${householdName}` : "Try again"}
            </button>
            <button
              className={styles.secondaryButton}
              disabled={busy}
              onClick={() => leaveTo("welcome")}
              type="button"
            >
              Not now
            </button>
          </div>
          <p className={styles.joinFootnote}>
            Signed in as {user?.displayName}.{" "}
            <button
              className={styles.inlineLink}
              disabled={busy || switching}
              onClick={() => void switchAccount()}
              type="button"
            >
              Switch account
            </button>
          </p>
        </>
      ) : (
        <>
          <div className={styles.joinActions}>
            <button
              className={styles.primaryButton}
              onClick={() => {
                joinAfterSignIn()
                navigate("register")
              }}
              type="button"
            >
              Create account to join
            </button>
            <button
              className={styles.secondaryButton}
              onClick={() => {
                joinAfterSignIn()
                navigate("login")
              }}
              type="button"
            >
              I already have an account
            </button>
          </div>
          <p className={styles.joinFootnote}>
            You’ll join {householdName} right after you sign in.
          </p>
        </>
      )}
    </JoinLayout>
  )
}

function JoinLayout({
  eyebrow,
  title,
  description,
  children,
}: {
  eyebrow: string
  title: string
  description: string
  children: React.ReactNode
}) {
  return (
    <main className={styles.page}>
      <div className={styles.shell}>
        <BrandHeader />
        <section className={styles.joinContent}>
          <p className={styles.eyebrow}>{eyebrow}</p>
          <h1 className={styles.title}>{title}</h1>
          <p className={styles.description}>{description}</p>
          {children}
        </section>
      </div>
    </main>
  )
}
