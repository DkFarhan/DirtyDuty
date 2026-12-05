"use client"

import { createContext, useCallback, useContext, useEffect, useMemo, useState } from "react"
import {
  clearPendingLink,
  readPendingLink,
  savePendingLink,
  type PendingHouseholdLink,
} from "./pending-link"

type JoinLinkContextValue = {
  /** The household link being joined, from /join/<token> or one kept through sign-in. */
  pending: PendingHouseholdLink | null
  /** False until the stored link has been read on this device. */
  loaded: boolean
  /** Join as soon as the person is fully signed in (they chose to sign up or sign in to join). */
  joinAfterSignIn: () => void
  /** Wait for a tap on Join again (after switching account). */
  waitForConfirmation: () => void
  /** Read the stored link again (after Join Household saved a pasted one). */
  reload: () => void
  /** Done with the link: joined, already in, not working, or "Not now". */
  finish: () => void
  /** "Welcome to <household>." on Home after joining. */
  welcomeHouseholdName: string | null
  showWelcome: (householdName: string) => void
  dismissWelcome: () => void
}

const JoinLinkContext = createContext<JoinLinkContextValue | null>(null)

export function JoinLinkProvider({
  children,
  initialToken,
}: {
  children: React.ReactNode
  initialToken?: string
}) {
  const [pending, setPending] = useState<PendingHouseholdLink | null>(null)
  const [welcomeHouseholdName, setWelcomeHouseholdName] = useState<string | null>(null)
  const [loaded, setLoaded] = useState(false)

  useEffect(() => {
    if (initialToken) {
      // A freshly opened link replaces any older one; it waits for a tap unless the same link
      // was already set to join after sign-in.
      const existing = readPendingLink()
      const autoJoin = existing?.token === initialToken && existing.autoJoin
      savePendingLink(initialToken, autoJoin)
    }
    setPending(readPendingLink())
    setLoaded(true)
  }, [initialToken])

  const update = useCallback((autoJoin: boolean) => {
    setPending((current) => {
      if (!current) return current
      savePendingLink(current.token, autoJoin)
      return readPendingLink() ?? { ...current, autoJoin }
    })
  }, [])

  const joinAfterSignIn = useCallback(() => update(true), [update])
  const waitForConfirmation = useCallback(() => update(false), [update])

  const finish = useCallback(() => {
    clearPendingLink()
    setPending(null)
    if (typeof window !== "undefined" && window.location.pathname.startsWith("/join/")) {
      // Leave /join/<token> so a reload doesn't open the link again.
      window.history.replaceState({}, "", "/")
    }
  }, [])

  const reload = useCallback(() => setPending(readPendingLink()), [])

  const showWelcome = useCallback((name: string) => setWelcomeHouseholdName(name), [])
  const dismissWelcome = useCallback(() => setWelcomeHouseholdName(null), [])

  const value = useMemo(
    () => ({
      pending,
      loaded,
      joinAfterSignIn,
      waitForConfirmation,
      reload,
      finish,
      welcomeHouseholdName,
      showWelcome,
      dismissWelcome,
    }),
    [
      pending,
      loaded,
      joinAfterSignIn,
      waitForConfirmation,
      reload,
      finish,
      welcomeHouseholdName,
      showWelcome,
      dismissWelcome,
    ],
  )

  return <JoinLinkContext.Provider value={value}>{children}</JoinLinkContext.Provider>
}

/** For screens that may render outside the app shell (tests, previews). */
export function useOptionalJoinLink() {
  return useContext(JoinLinkContext)
}

export function useJoinLink() {
  const context = useContext(JoinLinkContext)
  if (!context) throw new Error("useJoinLink must be used within a JoinLinkProvider")
  return context
}
